package com.rheinmetal.tianshu.api.tool;

/** Ids the dispatcher itself understands. They are not registered tools and never enter the catalogue. */
public final class ReservedToolCalls {

    public static final ToolId CANCEL = ToolId.of("minecraft", "tool.cancel");
    /** Unlike abandoning a request, requesting a stop leaves the action's own reply in flight. */
    public static final ToolId REQUEST_STOP = ToolId.of("minecraft", "tool.request_stop");
    public static final ToolId CATALOG = ToolId.of("minecraft", "tool.catalog");

    public static final String CANCEL_ID = CANCEL.toString();
    public static final String CATALOG_ID = CATALOG.toString();

    private ReservedToolCalls() {
    }
}
