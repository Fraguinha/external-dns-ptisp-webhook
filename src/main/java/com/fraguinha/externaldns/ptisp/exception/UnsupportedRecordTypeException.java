package com.fraguinha.externaldns.ptisp.exception;

public class UnsupportedRecordTypeException extends RuntimeException {

    public UnsupportedRecordTypeException(final String recordType) {
        super("Unsupported record type: " + recordType);
    }
}
