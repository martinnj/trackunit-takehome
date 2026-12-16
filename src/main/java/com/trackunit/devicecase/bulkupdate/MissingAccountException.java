package com.trackunit.devicecase.bulkupdate;

/** The request has no X-Account-Id header. */
class MissingAccountException extends RuntimeException {

    MissingAccountException(String message) {
        super(message);
    }
}
