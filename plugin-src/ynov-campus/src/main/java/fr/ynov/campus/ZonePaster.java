package fr.ynov.campus;

import java.io.File;
import java.io.FileInputStream;
import java.util.Set;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operation;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;
import org.bukkit.World;

/** Pastes the spawn island with WorldEdit. Kept separate so the plugin still loads without WorldEdit. */
final class ZonePaster {

    private ZonePaster() {}

    /**
     * Crops the schematic to the island, swaps the blocks in {@code stripped} for dirt, clears the terrain above and
     * fills below the footprint, then pastes so the island's surface layer sits on {@code groundY}.
     *
     * @param crop         {x1, y1, z1, x2, y2, z2}, relative to the schematic's minimum corner (inclusive)
     * @param surfaceLayer schematic layer (relative Y) that must end up at {@code groundY}
     */
    static void paste(File file, World world, int centerX, int centerZ, int groundY,
                      int[] crop, int surfaceLayer, Set<String> stripped) throws Exception {
        ClipboardFormat format = ClipboardFormats.findByFile(file);
        if (format == null) throw new IllegalArgumentException("Unknown schematic format: " + file.getName());
        Clipboard src;
        try (ClipboardReader reader = format.getReader(new FileInputStream(file))) {
            src = reader.read();
        }
        BlockVector3 base = src.getMinimumPoint();
        CuboidRegion cropRegion = new CuboidRegion(base.add(crop[0], crop[1], crop[2]), base.add(crop[3], crop[4], crop[5]));
        BlockArrayClipboard island = new BlockArrayClipboard(cropRegion);
        ForwardExtentCopy copy = new ForwardExtentCopy(src, cropRegion, island, cropRegion.getMinimumPoint());
        copy.setCopyingEntities(false);
        Operations.complete(copy);
        island.setOrigin(cropRegion.getMinimumPoint());

        BlockState dirt = BlockTypes.DIRT.getDefaultState();
        for (BlockVector3 p : island.getRegion()) {
            if (stripped.contains(island.getBlock(p).getBlockType().id())) island.setBlock(p, dirt);
        }

        int width = crop[3] - crop[0] + 1;
        int length = crop[5] - crop[2] + 1;
        int minX = centerX - width / 2;
        int minZ = centerZ - length / 2;
        int minY = groundY - (surfaceLayer - crop[1]);
        int height = crop[4] - crop[1] + 1;

        try (EditSession session = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(world))) {
            // Clear hills, trees and water above the surface, then lay a dirt bed under the island.
            session.setBlocks(new CuboidRegion(BlockVector3.at(minX - 1, groundY + 1, minZ - 1),
                    BlockVector3.at(minX + width, minY + height + 10, minZ + length)), BlockTypes.AIR.getDefaultState());
            session.setBlocks(new CuboidRegion(BlockVector3.at(minX, minY, minZ),
                    BlockVector3.at(minX + width - 1, groundY - 1, minZ + length - 1)), dirt);
            Operation op = new ClipboardHolder(island).createPaste(session)
                    .to(BlockVector3.at(minX, minY, minZ)).ignoreAirBlocks(true).build();
            Operations.complete(op);
        }
    }
}
