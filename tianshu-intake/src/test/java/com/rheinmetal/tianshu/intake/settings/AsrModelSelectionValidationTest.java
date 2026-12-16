package com.rheinmetal.tianshu.intake.settings;

import com.rheinmetal.tianshu.intake.model.AsrModelInfo;
import com.rheinmetal.tianshu.intake.model.AsrModelManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsrModelSelectionValidationTest {
    @Test
    void enabledAsrMayStayUnselectedUntilAModelIsDownloaded() {
        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(true, "", null, true, false).success());
    }

    @Test
    void enabledAsrRequiresTheSelectedModelToBeInstalled() {
        AsrModelInfo model = AsrModelManager.getAllModels().get(0);

        assertFalse(IntakeSettingsRegistrySource.validateModelSelection(true, model.localKey(), model, true, false).success());
    }

    /**
     * A download asks the module to refresh, the settings page is rebuilt, and the rebuilt page's own scan lands a
     * moment later. Until it does, nobody knows whether the model is installed, and refusing the save there told the
     * player "not installed" about a model that had just finished downloading.
     */
    @Test
    void anUnfinishedScanDoesNotRejectAModelTheCatalogKnows() {
        AsrModelInfo model = AsrModelManager.getAllModels().get(0);

        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(true, model.localKey(), model, false, false).success());
    }

    @Test
    void disabledAsrMayKeepNoModelSelected() {
        assertTrue(IntakeSettingsRegistrySource.validateModelSelection(false, "", null, true, false).success());
    }
}
