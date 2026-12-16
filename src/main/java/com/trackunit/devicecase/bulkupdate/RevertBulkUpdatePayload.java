package com.trackunit.devicecase.bulkupdate;

import java.util.List;

/** Either the new bulk update that does the revert, or the reason why it was refused. */
record RevertBulkUpdatePayload(BulkUpdate bulkUpdate, List<UserError> errors) {
}
