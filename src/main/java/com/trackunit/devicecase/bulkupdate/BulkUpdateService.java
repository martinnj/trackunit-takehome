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

        BulkUpdate bulkUpdate = repository.insertUpdate(accountId, setting.get().key(), value.get());
        for (String serialNumber : trimSortAndRemoveDuplicates(input.serialNumbers())) {
            addDevice(bulkUpdate, accountId, setting.get(), serialNumber);
        }
        return new CreateBulkUpdatePayload(bulkUpdate, List.of());
    }

    private void addDevice(BulkUpdate bulkUpdate, String accountId, Setting setting, String serialNumber) {
        Optional<DeviceInfo> device = directory.findDevice(serialNumber);
        if (device.isEmpty() || !device.get().accountId().equals(accountId)) {
            // The same reason for both, so the caller can't find out which devices other accounts have.
            skip(bulkUpdate, serialNumber, "UNKNOWN_DEVICE");
            return;
        }
        if (!setting.supportsModel(device.get().model())) {
            skip(bulkUpdate, serialNumber, "SETTING_NOT_SUPPORTED");
            return;
        }

        // Saved before anything is sent, so a revert knows the old value. Null if the device never reported it.
        String previousValue = gateway.reportedSettings(serialNumber).get(setting.key());
        boolean queued = repository.insertPending(
                bulkUpdate.id(), serialNumber, setting.key(), previousValue, bulkUpdate.value());
        if (!queued) {
            skip(bulkUpdate, serialNumber, "CHANGE_IN_PROGRESS");
        }
    }

    private void skip(BulkUpdate bulkUpdate, String serialNumber, String reason) {
        repository.insertSkipped(
                bulkUpdate.id(), serialNumber, bulkUpdate.settingKey(), bulkUpdate.value(), reason);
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
