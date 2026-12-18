package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.ActionSubject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The failure envelope distinguishes an expired action from an expired wait. */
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

    @Test
    void onlyAnExplicitBooleanMarksAnUnconfirmedOutcome() {
        var payload = new JsonObject();
        assertFalse(TianshuTools.isUnconfirmed(payload));
        payload.addProperty("unconfirmed", "true");
        assertFalse(TianshuTools.isUnconfirmed(payload));
        payload.addProperty("unconfirmed", false);
        assertFalse(TianshuTools.isUnconfirmed(payload));
        payload.addProperty("unconfirmed", true);
        assertTrue(TianshuTools.isUnconfirmed(payload));
    }
}
