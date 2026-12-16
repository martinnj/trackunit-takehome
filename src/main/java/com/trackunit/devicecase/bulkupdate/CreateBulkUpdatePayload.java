package com.trackunit.devicecase.bulkupdate;

import java.util.List;

/** Either the stored bulk update, or the reasons why the request was rejected. */
record CreateBulkUpdatePayload(BulkUpdate bulkUpdate, List<UserError> errors) {
}
