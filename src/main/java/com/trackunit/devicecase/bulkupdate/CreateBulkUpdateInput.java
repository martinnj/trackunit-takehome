package com.trackunit.devicecase.bulkupdate;

import java.util.List;

/** What the caller asks for, not validated yet. The GraphQL schema guarantees that nothing in it is null. */
record CreateBulkUpdateInput(String settingKey, String value, List<String> serialNumbers) {
}
