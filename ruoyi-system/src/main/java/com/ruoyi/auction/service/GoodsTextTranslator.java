package com.ruoyi.auction.service;

public interface GoodsTextTranslator {
    boolean available();
    Result translate(String text) throws Exception;
    /** kind is GoodsTranslationText.KIND_COPY or KIND_NAME; providers without a separate name prompt translate both the same way. */
    default Result translate(String text,String kind) throws Exception { return translate(text); }
    final class Result {
        public final String text,note;
        public Result(String text,String note) { this.text=text;this.note=note; }
    }
    /** Provider failure carrying enough detail for the queue to pick a free retry, a counted attempt or a terminal skip. */
    class TranslationException extends java.io.IOException {
        private static final long serialVersionUID=1L;
        /** Infrastructure trouble (transport fault, HTTP 401/403/408/429/5xx): the text is fine, so retry for free and never spend an attempt or a character. */
        public final boolean retryable;
        /** Deterministic dead end (truncated, filtered): the same text can never succeed, so close the job instead of burning five attempts. */
        public final boolean terminal;
        /** HTTP status when the failure came from a response; 0 for transport faults. */
        public final int httpStatus;
        public TranslationException(String message,boolean retryable,boolean terminal,int httpStatus) { super(message);this.retryable=retryable;this.terminal=terminal;this.httpStatus=httpStatus; }
    }
}
