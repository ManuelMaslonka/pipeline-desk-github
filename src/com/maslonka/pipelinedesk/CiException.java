package com.maslonka.pipelinedesk;

/** The message is shown to the user. */
final class CiException extends Exception {
    /** The HTTP status when the server refused the request, otherwise 0. */
    final int status;

    CiException(String message) {
        this(message, null);
    }

    CiException(String message, Throwable cause) {
        this(message, cause, 0);
    }

    CiException(String message, Throwable cause, int status) {
        super(message, cause);
        this.status = status;
    }
}
