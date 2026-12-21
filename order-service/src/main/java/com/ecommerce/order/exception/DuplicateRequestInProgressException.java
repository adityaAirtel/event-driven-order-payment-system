package com.ecommerce.order.exception;

public class DuplicateRequestInProgressException extends RuntimeException {
    public DuplicateRequestInProgressException(String message) {
        super(message);
    }
}
