package com.rheinmetal.tianshu.api.tool;

/** The outcome of asking an in-flight tool call to stop cooperatively. */
public enum StopRequestStatus {
    /** This handle accepted the first request locally. The original result confirms how the action ended. */
    ACCEPTED,
    /** A stop request for this same in-flight call was already accepted. */
    ALREADY_REQUESTED,
    /** The call has already produced its terminal result. */
    ALREADY_FINISHED,
    /** The call is still running but does not support cooperative stop requests. */
    UNSUPPORTED
}
