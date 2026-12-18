package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.ActionSubject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A failure that knows whether the work is over.
 *
 * <p>Two endings look alike from far away and mean opposite things: the action ran out of its own budget (it is over,
 * and the report says how far it got), and the caller stopped waiting (it may still be running). Only the second may be
 * retried by asking again, and only the first may be judged by its report — so the envelope has to say which it is.</p>
 */
class ToolExceptionEnvelopeTest {

    @Test
    void aCallerGivingUpSaysTheOutcomeIsUnknown() {
        ToolException timeout = ToolException.unconfirmed(ToolError.TIMEOUT, "did not answer in time");

        JsonObject envelope = TianshuTools.failureEnvelope(timeout);

        assertEquals("TIMEOUT", envelope.get("code").getAsString());
        assertTrue(envelope.get("unconfirmed").getAsBoolean());
        assertFalse(envelope.has("report"), "nothing came back, so there is no report to attach");
    }

    @Test
    void anActionThatRanOutOfItsOwnTimeIsFinalAndCarriesItsReport() {
        ActionReport report = ActionReport.of(ActionSubject.BODY, ActionOutcome.TIMED_OUT, "mining timed out");
        ToolException expired = ToolException.carrying(ToolError.TIMEOUT, "mining timed out", report);

        JsonObject envelope = TianshuTools.failureEnvelope(expired);

        assertEquals("TIMEOUT", envelope.get("code").getAsString());
        assertFalse(envelope.has("unconfirmed"), "the action is over; only its report describes it");
        assertEquals("BODY", envelope.getAsJsonObject("report").get("subject").getAsString());
        assertEquals("TIMED_OUT", envelope.getAsJsonObject("report").get("outcome").getAsString());
    }

    /** The transport path itself: a deadline from the caller, not from the action. */
    @Test
    void theTransportGivingUpProducesTheUnknownOutcome() {
        ToolException translated = translate(new TimeoutException("waited too long"));

        assertEquals(ToolError.TIMEOUT, translated.code());
        assertTrue(translated.unconfirmed());
        assertTrue(translated.wireMessage().contains("same requestId"),
                "the message must tell a caller how to retry safely: " + translated.wireMessage());
    }

    private static ToolException translate(Throwable failure) {
        try {
            var method = TianshuTools.class.getDeclaredMethod("translate", Throwable.class, ToolId.class);
            method.setAccessible(true);
            return (ToolException) method.invoke(null, failure, ToolId.of("minecraft", "entity.mine"));
        } catch (ReflectiveOperationException inaccessible) {
            throw new IllegalStateException(inaccessible);
        }
    }
}
