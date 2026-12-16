package com.trackunit.devicecase.bulkupdate;

/** A problem with the request as a whole, which the caller can fix. */
record UserError(String code, String message) {
}
