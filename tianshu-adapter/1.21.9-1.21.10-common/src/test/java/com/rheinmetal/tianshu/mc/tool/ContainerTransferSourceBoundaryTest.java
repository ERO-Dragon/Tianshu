package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The boundary between the transfer tool and the storage it moves items in: the tool must address slots the same way
 * the inspect tool reports them, and it must not write anything the store refused.
 */
class ContainerTransferSourceBoundaryTest {

    private static final String SOURCES = SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/tool/");

    @Test
    void transferMovesByTheRequestedSlotThroughTheResolvedStore() throws Exception {
        String transfer = read(SOURCES + "ContainerTransferSource.java");
        assertTrue(transfer.contains("ItemStoreTransfer.move("));
        assertTrue(transfer.contains("request.toPlayer() ? request.containerSlot() : request.playerSlot()"));
        assertTrue(transfer.contains("request.toPlayer() ? request.playerSlot() : request.containerSlot()"));
        // The block side is resolved through the shared resolution, which is what makes its slot numbers the ones
        // container.inspect reports — two different resolutions would let a caller fill a slot it never saw.
        assertTrue(transfer.contains("ItemStores.of(holder.level(), pos, probe)"));
    }

    @Test
    void shortOperationsAreRejectedBeforeAnyParticipantCommits() throws Exception {
        String operation = read(SOURCES + "ItemStoreTransfer.java");
        assertTrue(operation.contains("source.extract(sourceSlot, amount) != amount"));
        assertTrue(operation.contains("target.insert(targetSlot, moving) != amount"));
        assertTrue(operation.indexOf("source.prepareCommit()") < operation.indexOf("source.commit()"));
        assertTrue(operation.indexOf("target.prepareCommit()") < operation.indexOf("target.commit()"));
    }

    @Test
    void theStoreHonorsSlotCapacityBeforeAnythingIsWritten() throws Exception {
        String container = read(SOURCES + "ContainerStore.java");
        assertTrue(container.contains("isSameItemSameComponents"), "a slot holding another item takes nothing");
        assertTrue(container.contains("container.getMaxStackSize()"), "capacity comes from the container");
        assertTrue(container.contains("container.canPlaceItem(slot, stack)"), "the container's own rule decides");
    }

    @Test
    void theResolutionPrefersTheLoadersOwnStorageOverTheVanillaWrapper() throws Exception {
        String resolver = read(SOURCES + "ItemStores.java");
        int handled = resolver.indexOf("effective.items(level, pos)");
        int fallback = resolver.indexOf("instanceof Container");
        assertTrue(handled >= 0, "the loader's item storage is consulted at all");
        assertTrue(fallback > handled, "the vanilla container is the fallback, not the first choice");
    }

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(relative), StandardCharsets.UTF_8);
    }
}
