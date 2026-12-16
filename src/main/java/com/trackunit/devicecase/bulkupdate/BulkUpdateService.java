package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceDirectory;
import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicecase.gateway.DeviceInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Validates and stores bulk updates. It never contacts a device; that is the worker's job.
 *
 * <p>Every method the controller calls takes the account id, so an operation can't skip the account check unnoticed.
 */
@Service
class BulkUpdateService {

    private final BulkUpdateRepository repository;
    private final DeviceDirectory directory;
    private final DeviceGateway gateway;

    BulkUpdateService(BulkUpdateRepository repository, DeviceDirectory directory, DeviceGateway gateway) {
        this.repository = repository;
        this.directory = directory;
        this.gateway = gateway;
    }

    /** A problem with the request rejects all of it. A problem with one device leaves out only that device. */
    @Transactional
    CreateBulkUpdatePayload create(String accountId, CreateBulkUpdateInput input) {
        Optional<Setting> setting = Setting.fromKey(input.settingKey());
        Optional<String> value = setting.flatMap(known -> known.normalise(input.value()));

        List<UserError> errors = new ArrayList<>();
        if (setting.isEmpty()) {
            errors.add(new UserError("UNKNOWN_SETTING", "There is no setting '" + input.settingKey() + "'"));
        } else if (value.isEmpty()) {
            errors.add(new UserError("INVALID_VALUE",
                    "'" + input.value() + "' is not allowed for " + input.settingKey()));
        }
        if (input.serialNumbers().isEmpty()) {
            errors.add(new UserError("NO_DEVICES", "List at least one serial number"));
        }
        if (!errors.isEmpty()) {
            return new CreateBulkUpdatePayload(null, errors);
        }

        long id = repository.insertUpdate(accountId, setting.get().key(), value.get());
        for (String serialNumber : trimSortAndRemoveDuplicates(input.serialNumbers())) {
            addDevice(id, accountId, setting.get(), value.get(), serialNumber);
        }
        return new CreateBulkUpdatePayload(repository.findBulkUpdate(accountId, id).orElseThrow(), List.of());
    }

    /**
     * Creates a new bulk update that gives each device its value from before the original. Every device of the original
     * is listed in it, and those that can't or shouldn't be restored are left out with a reason.
     */
    @Transactional
    RevertBulkUpdatePayload revert(String accountId, long originalId) {
        Optional<BulkUpdate> original = repository.findBulkUpdate(accountId, originalId);
        if (original.isEmpty()) {
            return refuseRevert("NOT_FOUND", "There is no bulk update " + originalId);
        }
        if (original.get().status().equals("IN_PROGRESS")) {
            return refuseRevert("ORIGINAL_IN_PROGRESS",
                    "Bulk update " + originalId + " is still running. Try again when it has finished");
        }

        String settingKey = original.get().settingKey();
        Set<String> restoredEarlier = repository.findRestoredDevices(originalId);
        long id = repository.insertRevert(accountId, settingKey, originalId);
        // In serial number order, for the same reason as in create.
        for (BulkUpdateDevice device : repository.findDevices(accountId, originalId)) {
            addDeviceToRevert(id, settingKey, device, restoredEarlier.contains(device.serialNumber()));
        }
        return new RevertBulkUpdatePayload(repository.findBulkUpdate(accountId, id).orElseThrow(), List.of());
    }

    /** Empty if there is no such bulk update in this account. */
    Optional<BulkUpdate> find(String accountId, long id) {
        return repository.findBulkUpdate(accountId, id);
    }

    List<BulkUpdateDevice> findDevices(String accountId, long bulkUpdateId) {
        return repository.findDevices(accountId, bulkUpdateId);
    }

    /** Oldest first. */
    List<BulkUpdate> findRevertsOf(String accountId, long bulkUpdateId) {
        List<BulkUpdate> reverts = new ArrayList<>();
        for (long id : repository.findRevertIds(accountId, bulkUpdateId)) {
            reverts.add(repository.findBulkUpdate(accountId, id).orElseThrow());
        }
        return reverts;
    }

    private void addDevice(long bulkUpdateId, String accountId, Setting setting, String value, String serialNumber) {
        Optional<DeviceInfo> device = directory.findDevice(serialNumber);
        if (device.isEmpty() || !device.get().accountId().equals(accountId)) {
            // The same reason for both, so the caller can't find out which devices other accounts have.
            repository.insertSkipped(bulkUpdateId, serialNumber, setting.key(), value, "UNKNOWN_DEVICE");
            return;
        }
        if (!setting.supportsModel(device.get().model())) {
            repository.insertSkipped(bulkUpdateId, serialNumber, setting.key(), value, "SETTING_NOT_SUPPORTED");
            return;
        }

        // Saved before anything is sent, so a revert knows the old value. Null if the device never reported it.
        String previousValue = gateway.reportedSettings(serialNumber).get(setting.key());
        boolean queued = repository.insertPending(bulkUpdateId, serialNumber, setting.key(), previousValue, value);
        if (!queued) {
            repository.insertSkipped(bulkUpdateId, serialNumber, setting.key(), value, "CHANGE_IN_PROGRESS");
        }
    }

    private static RevertBulkUpdatePayload refuseRevert(String code, String message) {
        return new RevertBulkUpdatePayload(null, List.of(new UserError(code, message)));
    }

    /** @param original what happened to the device in the update that is being reverted */
    private void addDeviceToRevert(long revertId, String settingKey, BulkUpdateDevice original,
                                   boolean restoredEarlier) {
        String serialNumber = original.serialNumber();
        String oldValue = original.previousValue();

        Optional<String> reason = reasonNothingToRestore(original, restoredEarlier);
        if (reason.isPresent()) {
            repository.insertSkipped(revertId, serialNumber, settingKey, oldValue, reason.get());
            return;
        }

        // Compared with what the device reported, not with what was requested: a GW200 asked for 30 seconds reports 60.
        String currentValue = gateway.reportedSettings(serialNumber).get(settingKey);
        if (!original.reportedValue().equals(currentValue)) {
            repository.insertSkipped(revertId, serialNumber, settingKey, oldValue, "CHANGED_SINCE");
            return;
        }

        boolean queued = repository.insertPending(revertId, serialNumber, settingKey, currentValue, oldValue);
        if (!queued) {
            repository.insertSkipped(revertId, serialNumber, settingKey, oldValue, "CHANGE_IN_PROGRESS");
        }
    }

    /** The checks on our own records. Empty if the original changed the device and it still needs restoring. */
    private static Optional<String> reasonNothingToRestore(BulkUpdateDevice original, boolean restoredEarlier) {
        if (original.state().equals("TIMED_OUT")) {
            return Optional.of("ORIGINAL_TIMED_OUT");
        }
        if (original.state().equals("FAILED") || original.state().equals("SKIPPED")) {
            return Optional.of("NOT_CHANGED_BY_ORIGINAL");
        }
        if (original.previousValue() == null) {
            return Optional.of("PREVIOUS_VALUE_UNKNOWN");
        }
        if (original.previousValue().equals(original.reportedValue())) {
            return Optional.of("NOT_CHANGED_BY_ORIGINAL");
        }
        return restoredEarlier ? Optional.of("ALREADY_REVERTED") : Optional.empty();
    }

    /** Sorted, because two simultaneous requests that insert the same devices in a different order can deadlock. */
    private static SortedSet<String> trimSortAndRemoveDuplicates(List<String> serialNumbers) {
        SortedSet<String> result = new TreeSet<>();
        for (String serialNumber : serialNumbers) {
            result.add(serialNumber.trim());
        }
        return result;
    }
}
