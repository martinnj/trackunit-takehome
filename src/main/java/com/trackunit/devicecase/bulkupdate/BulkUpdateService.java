package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceDirectory;
import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicecase.gateway.DeviceInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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

    /** Empty if there is no such bulk update in this account. */
    Optional<BulkUpdate> find(String accountId, long id) {
        return repository.findBulkUpdate(accountId, id);
    }

    List<BulkUpdateDevice> findDevices(String accountId, long bulkUpdateId) {
        return repository.findDevices(accountId, bulkUpdateId);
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

    /** Sorted, because two simultaneous requests that insert the same devices in a different order can deadlock. */
    private static SortedSet<String> trimSortAndRemoveDuplicates(List<String> serialNumbers) {
        SortedSet<String> result = new TreeSet<>();
        for (String serialNumber : serialNumbers) {
            result.add(serialNumber.trim());
        }
        return result;
    }
}
