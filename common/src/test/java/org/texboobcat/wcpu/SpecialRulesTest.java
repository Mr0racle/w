package org.texboobcat.wcpu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecialRulesTest {

    @Test
    void everythingIsOffWithoutAFile(@TempDir Path dir) {
        SpecialRules.load(dir);
        assertTrue(SpecialRules.activeIds().isEmpty());
        assertFalse(SpecialRules.enabled("anything"));
    }

    @Test
    void unknownAndUnreadableEntriesStayOff(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(SpecialRules.FILE_NAME), "no-such-rule=true\n\\u12 broken=true\n");
        SpecialRules.load(dir);
        assertTrue(SpecialRules.activeIds().isEmpty());
    }

    @Test
    void anUnknownRuleCannotBeSwitched(@TempDir Path dir) throws Exception {
        SpecialRules.load(dir);
        assertFalse(SpecialRules.setEnabled("no-such-rule", true));
        assertFalse(Files.exists(dir.resolve(SpecialRules.FILE_NAME)));
    }

    @Test
    void aMixinOfNoRuleIsNeverApplied() {
        assertFalse(SpecialRules.mixinAllowed("NotARuleMixin"));
    }

    @Test
    void aRuleIsSwitchedOnAndSurvivesReload(@TempDir Path dir) throws Exception {
        SpecialRules.load(dir);
        assertFalse(SpecialRules.enabled(SpecialRules.CHAIN_CONVEYOR_ID));
        assertFalse(SpecialRules.mixinAllowed("ChainConveyorInboxMixin"));

        assertTrue(SpecialRules.setEnabled(SpecialRules.CHAIN_CONVEYOR_ID, true));
        assertFalse(SpecialRules.setEnabled(SpecialRules.CHAIN_CONVEYOR_ID, true), "already on");

        SpecialRules.load(dir);
        assertTrue(SpecialRules.enabled(SpecialRules.CHAIN_CONVEYOR_ID));
        assertTrue(SpecialRules.mixinAllowed("ChainConveyorInboxMixin"));
        assertEquals(java.util.List.of(SpecialRules.CHAIN_CONVEYOR_ID), SpecialRules.activeIds());

        assertTrue(SpecialRules.setEnabled(SpecialRules.CHAIN_CONVEYOR_ID, false));
        SpecialRules.load(dir);
        assertFalse(SpecialRules.enabled(SpecialRules.CHAIN_CONVEYOR_ID));
    }

    @Test
    void theChainConveyorStopgapGoesWhenItsRuleIsOn(@TempDir Path dir) throws Exception {
        SpecialRules.load(dir);
        assertTrue(BuiltInCompatibility.mainThreadBlockEntities(id -> id.equals("create"))
            .contains("create:chain_conveyor"));
        SpecialRules.setEnabled(SpecialRules.CHAIN_CONVEYOR_ID, true);
        assertFalse(BuiltInCompatibility.mainThreadBlockEntities(id -> id.equals("create"))
            .contains("create:chain_conveyor"));
        SpecialRules.setEnabled(SpecialRules.CHAIN_CONVEYOR_ID, false);
    }
}
