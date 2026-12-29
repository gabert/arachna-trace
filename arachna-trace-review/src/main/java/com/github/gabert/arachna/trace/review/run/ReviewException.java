package com.github.gabert.arachna.trace.review.run;

/** A problem the user can solve; its message is shown without a stack trace. */
public final class ReviewException extends RuntimeException {

    public ReviewException(String message) {
        super(message);
    }
}
