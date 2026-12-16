package com.rheinmetal.tianshu.intake.settings;

import com.rheinmetal.tianshu.intake.model.AsrModelInfo;
import com.rheinmetal.tianshu.intake.model.AsrModelManager;
import com.rheinmetal.tianshu.model.ModelAvailabilitySnapshot;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsrModelSelectionValidationTest {
    @Test
    void enabledAsrMayStayUnselectedUntilAModelIsDownloaded() {
        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(true, "", null, ModelAvailabilitySnapshot.empty()).success());
    }

    @Test
    void enabledAsrRequiresTheSelectedModelToBeInstalled() {
        AsrModelInfo model = AsrModelManager.getAllModels().get(0);

        ModelAvailabilitySnapshot scan = new ModelAvailabilitySnapshot(
                Map.of(model.localKey(), new ModelAvailabilitySnapshot.Entry(false, 0)), true, 1);
        assertFalse(IntakeSettingsRegistrySource.validateModelSelection(true, model.localKey(), model, scan).success());
    }

    @Test
    void anUnfinishedScanDoesNotRejectAModelTheCatalogKnows() {
        AsrModelInfo model = AsrModelManager.getAllModels().get(0);

        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(
                true, model.localKey(), model, ModelAvailabilitySnapshot.empty()).success());
    }

    @Test
    void aCompletedScanAcceptsTheInstalledModel() {
        AsrModelInfo model = AsrModelManager.getAllModels().get(0);
        ModelAvailabilitySnapshot scan = new ModelAvailabilitySnapshot(
                Map.of(model.localKey(), new ModelAvailabilitySnapshot.Entry(true, 0)), true, 1);

        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(true, model.localKey(), model, scan).success());
    }

    @Test
    void disabledAsrMayKeepNoModelSelected() {
        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(false, "", null, ModelAvailabilitySnapshot.empty()).success());
    }
}
