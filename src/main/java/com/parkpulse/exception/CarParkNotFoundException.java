package com.parkpulse.exception;

/**
 * Thrown when a car park lookup by its {@code carParkNo} identifier finds no match.
 * Mapped to HTTP 404 by {@link GlobalExceptionHandler}.
 */
public class CarParkNotFoundException extends RuntimeException {

    public CarParkNotFoundException(String carParkId) {
        super("Car park not found: " + carParkId);
    }
}
