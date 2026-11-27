package com.ruoyi.auction.service;

/** The only seam between the support queue and whichever provider is configured: nothing above this interface knows about HTTP or JSON. */
public interface ChatModelClient {
    /** Key configured. False is a normal operating state, not a fault: the queue then answers from the reviewed knowledge base or hands the thread to a human. */
    boolean available();
    /** Contract shape, the reply text alone. Failures leave as exceptions so the caller can tell a counted retry from an immediate handoff. */
    String complete(String system,String user) throws Exception;
    /** What the queue actually calls: the same request plus the token counts it meters against the daily ceiling. A client that only implements
     *  the contract reports zero tokens here, which disables nothing but the ceiling for it. */
    default Usage call(String system,String user) throws Exception { return new Usage(complete(system,user),0,0); }
    /** A configuration fault the console should name instead of a model (unknown provider, malformed key); null when the setup is sound. Never contains the key. */
    default String problem() { return null; }
    /** Names for the log row; never a key or an endpoint. */
    default String provider() { return getClass().getSimpleName(); }
    default String model() { return null; }
    final class Usage {
        public final String text;public final int promptTokens,completionTokens;
        public Usage(String text,int promptTokens,int completionTokens) { this.text=text;this.promptTokens=promptTokens;this.completionTokens=completionTokens; }
    }
    /** Provider failure carrying enough detail for the queue to choose one more attempt or a handoff. */
    class ModelException extends java.io.IOException {
        private static final long serialVersionUID=1L;
        /** Infrastructure trouble (transport fault, HTTP 401/403/408/429/5xx): the question is fine, so a later attempt may land. Everything else is answered by a human instead. */
        public final boolean retryable;
        /** HTTP status when the failure came from a response; 0 for transport faults. */
        public final int httpStatus;
        /** Tokens the provider billed for a reply that was then rejected (truncated, filtered, empty): they still count against the daily ceiling. */
        public int promptTokens,completionTokens;
        public ModelException(String message,boolean retryable,int httpStatus) { super(message);this.retryable=retryable;this.httpStatus=httpStatus; }
        public ModelException tokens(int prompt,int completion) { promptTokens=prompt;completionTokens=completion;return this; }
    }
}
