package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.plugins.WPPluginManager;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.Chunk;
import org.pepsoft.util.undo.UndoManager;
import org.pepsoft.worldpainter.Road.Node;

import java.lang.reflect.Proxy;
import java.awt.Rectangle;
import java.awt.Point;
import java.io.*;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;
import static org.pepsoft.worldpainter.Road.ROADS;

public class RoadTest {
    private final Dimension dimension = new World2(DefaultPlugin.JAVA_ANVIL_1_19, 42,
            TileFactoryFactory.createFlatTileFactory(42, Terrain.GRASS, -64, 320, 70, 62, false, false))
            .getDimension(NORMAL_DETAIL);
    private final Road line = new Road(List.of(new Node(-5, 10), new Node(10, 10)), 3, Terrain.COBBLESTONE, false);

    @Test
    public void hillSwitchbacksMeetGradeAndRadiusOrReportNoCandidate() {
        addRoutingTerrain(2, (x, z) -> 70 + x / 8 + Math.abs(z - 64) / 8, false);
        Node start = new Node(24, 64), finish = new Node(208, 64);
        var options = new RoadSwitchbacks.Options(10, 12, 72);
        var result = RoadSwitchbacks.plan(dimension, start, finish, line.defaultStyle(), options, () -> false);
        assertNotNull(result);
        assertTrue(result.road().curved());
        assertTrue(result.length() >= 230);
        assertTrue(result.gradePercent() <= 10.00000001);
        assertTrue(result.radius() >= 12);
        assertEquals(Integer.valueOf(73), result.road().nodeAt(0).elevation());
        assertEquals(Integer.valueOf(96), result.road().nodeAt(result.road().segmentCount()).elevation());
        assertTrue(result.cutDepth() > 0);
        assertNull(RoadSwitchbacks.plan(dimension, start, finish, line.defaultStyle(),
                new RoadSwitchbacks.Options(3, 96, 16), () -> false));
    }

    @Test
    public void retainingWallsFollowCutAndFillAndLeaveCrossingsOpen() {
        addRoutingTerrain(1, (x, z) -> z < 36 ? (x < 32 ? 82 : x < 48 ? 58 : 70) : z > 42 ? 58 : 70, false);
        Tile tile = dimension.getTileForEditing(0, 0);
        tile.setBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, 8, 35, true);
        RoadDesign.Side left = new RoadDesign.Side(RoadDesign.Side.EMPTY.shoulder(), RoadDesign.Side.EMPTY.sidewalk(),
                RoadDesign.Side.EMPTY.ditch(), new RoadDesign.Wall(2, Terrain.DIORITE));
        Road road = new Road(List.of(new Node(4, 40, 70, null, null), new Node(62, 40, 70, null, null)),
                8, Terrain.ANDESITE, false, null, false, false, true, 1)
                .withDesign(new RoadDesign.Settings(new RoadDesign.Roadsides(left, RoadDesign.Side.EMPTY),
                        RoadDesign.Entrance.NONE, RoadDesign.Entrance.NONE, 0));
        Road crossing = new Road(List.of(new Node(24, 21), new Node(24, 57)), 5, Terrain.COBBLESTONE, false);
        List<Road> roads = List.of(road, crossing);
        dimension.setAttribute(ROADS, roads, true);
        if (WPPluginManager.getInstance() == null) {
            WPPluginManager.initialise(null, WPContext.INSTANCE);
        }
        var scene = RoadPreview.build(dimension, roads, 0, 0.5,
                material -> material.isNamed(Material.DIORITE.name) ? 0xabcdef : 0x113355, () -> false);
        assertEquals(0xabcdef, scene.colours()[scene.index(12, 76, 35)]);
        assertEquals(0xabcdef, scene.colours()[scene.index(36, 64, 35)]);
        assertEquals(58, dimension.getIntHeightAt(12, 45));

        Road.applyForExport(dimension, null);
        assertEquals(82, dimension.getIntHeightAt(12, 33));
        assertTrue(dimension.getIntHeightAt(12, 45) > 58);
        assertEquals(58, dimension.getIntHeightAt(12, 49));
        Chunk[] chunks = new Chunk[4];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = new MC118AnvilChunk(i, 2, -64, 320);
        }
        RoadStructures.export(dimension, DefaultPlugin.JAVA_ANVIL_1_19, worldForChunks(chunks),
                new Rectangle(0, 0, 128, 128));
        assertSame(Material.DIORITE, chunks[0].getMaterial(12, 76, 3));
        assertSame(Material.DIORITE, chunks[2].getMaterial(4, 64, 3));
        assertSame(Material.AIR, chunks[0].getMaterial(8, 76, 3));
        assertSame(Material.AIR, chunks[1].getMaterial(8, 76, 3));
        assertSame(Material.AIR, chunks[3].getMaterial(4, 70, 3));
    }

    @Test
    public void asymmetricRoadsideMaterialsAndHeightsExport() {
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int y = 0; y < Constants.TILE_SIZE; y++) {
                tile.setHeight(x, y, 64);
            }
        }
        dimension.addTile(tile);
        var left = new RoadDesign.Side(new RoadDesign.Band(2, Terrain.GRAVEL, 0),
                new RoadDesign.Band(3, Terrain.DIORITE, 1), RoadDesign.Side.EMPTY.ditch());
        var right = new RoadDesign.Side(RoadDesign.Side.EMPTY.shoulder(), RoadDesign.Side.EMPTY.sidewalk(),
                new RoadDesign.Band(3, Terrain.SAND, -2));
        Road road = new Road(List.of(new Node(14, 32), new Node(66, 32)), 8, Terrain.COBBLESTONE, false)
                .withDesign(new RoadDesign.Settings(new RoadDesign.Roadsides(left, right),
                        RoadDesign.Entrance.NONE, RoadDesign.Entrance.NONE, 0));
        dimension.setAttribute(ROADS, List.of(road), true);
        Road.applyForExport(dimension, null);
        assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(36, 32));
        assertSame(Terrain.GRAVEL, dimension.getTerrainAt(36, 27));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(36, 25));
        assertEquals(65, dimension.getHeightAt(36, 25), 0);
        assertSame(Terrain.SAND, dimension.getTerrainAt(36, 38));
        assertEquals(62, dimension.getHeightAt(36, 38), 0);
    }

    @Test
    public void roadsideWidthTapersAcrossAdjacentSegmentStyles() {
        var left = new RoadDesign.Side(new RoadDesign.Band(8, Terrain.GRAVEL, 0),
                RoadDesign.Side.EMPTY.sidewalk(), RoadDesign.Side.EMPTY.ditch());
        Road.Style next = new Road.Style(8, Terrain.COBBLESTONE, null, false, 1)
                .withRoadsides(new RoadDesign.Roadsides(left, RoadDesign.Side.EMPTY));
        Road road = new Road(List.of(new Node(10, 32), new Node(40, 32, null, null, next),
                new Node(70, 32)), 8, Terrain.COBBLESTONE, false);
        var strips = RoadDesign.strips(road.sections());
        assertEquals(2, strips.size());
        assertFalse(strips.get(0).shape().contains(25.5, 27));
        assertTrue(strips.get(0).shape().contains(39.5, 26));
        assertTrue(strips.get(1).shape().contains(40.75, 26));
        assertFalse(strips.get(1).shape().contains(40.75, 22));
        assertTrue(strips.get(1).shape().contains(52.5, 22));
    }

    @Test
    public void junctionMarkingsAreClippedAndFollowLinkedEnd() {
        var junction = java.util.UUID.randomUUID();
        var end = new Node(42, 42, null, junction, null);
        Road cross = new Road(List.of(new Node(42, 10), end, new Node(42, 75)), 9, Terrain.COBBLESTONE, false);
        Road approach = new Road(List.of(new Node(6, 42), end), 12, Terrain.COBBLESTONE, false,
                null, true, false, false, 1, false, 4, Terrain.DIORITE)
                .withDesign(new RoadDesign.Settings(RoadDesign.Roadsides.NONE, RoadDesign.Entrance.NONE,
                        new RoadDesign.Entrance(RoadDesign.Priority.YIELD, true, List.of(RoadDesign.Direction.LEFT, RoadDesign.Direction.RIGHT)), 0));
        var layout = RoadRamp.layout(List.of(cross, approach));
        var before = RoadDesign.markings(layout, 1);
        assertEquals(4, before.size());
        for (var detail : before) {
            var shape = new java.awt.geom.Area(detail.markings());
            assertFalse(shape.isEmpty());
            shape.intersect(layout.crossings().get(1));
            assertTrue(shape.isEmpty());
        }
        var changed = Road.replaceLinked(List.of(cross, approach), 0,
                cross.withNodes(List.of(cross.nodeAt(0), end.at(48, 48), cross.nodeAt(2))));
        var after = RoadDesign.markings(RoadRamp.layout(changed), 1);
        assertEquals(4, after.size());
        assertNotEquals(before.get(0).anchor(), after.get(0).anchor());
        assertTrue(RoadDesign.markings(RoadRamp.layout(List.of(approach)), 0).isEmpty());
    }

    @Test
    public void bendCorrectionImprovesRadiusAndKeepsEndpoints() {
        Road road = new Road(List.of(new Node(10, 10), new Node(44, 10), new Node(44, 45)),
                7, Terrain.COBBLESTONE, false);
        assertEquals(0, RoadDesign.bends(road, 12).worstRadius(), 0);
        Road proposal = RoadDesign.soften(road, 12);
        assertTrue(proposal.curved());
        assertTrue(RoadDesign.bends(proposal, 12).worstRadius() > 0);
        assertEquals(road.nodeAt(0), proposal.nodeAt(0));
        assertEquals(road.nodeAt(2), proposal.nodeAt(2));
    }

    @Test
    public void roundaboutEntranceFollowsDragAndRebuildsCrossing() {
        var junction = java.util.UUID.randomUUID();
        Road ring = Road.roundabout(40, 40, 16, line.defaultStyle(), false, false);
        var points = new java.util.ArrayList<>(ring.nodes());
        Node east = points.get(0);
        points.set(0, new Node(east.x(), east.y(), 70, junction, null));
        ring = ring.withNodes(points);
        Road approach = line.withNodes(List.of(new Node(78, 40), points.get(0)));
        List<Road> original = List.of(ring, approach);
        List<Road> moved = Road.slideRoundaboutEntrance(original, junction, 40.5, 65.5);
        assertEquals(40, moved.get(1).nodeAt(1).x());
        assertEquals(56, moved.get(1).nodeAt(1).y());
        assertEquals(Integer.valueOf(70), moved.get(1).nodeAt(1).elevation());
        assertNull(moved.get(0).nodeAt(0).junction());
        assertEquals(junction, moved.get(0).nodeAt(4).junction());
        var crossings = RoadRamp.layout(moved).crossings();
        assertTrue(crossings.get(0).contains(40.9, 56.4));
        assertFalse(crossings.get(0).contains(56.5, 40.5));
        assertEquals(junction, original.get(0).nodeAt(0).junction());
    }

    @Test
    public void gradeReportsSteepnessAtTheSameMapCoordinatesAsTheProfile() {
        RoadGrade.Vertex start = new RoadGrade.Vertex(10.5, 20.5, 0, 60, 70);
        RoadGrade.Vertex finish = new RoadGrade.Vertex(14.5, 20.5, 4, 62, 69);
        assertEquals(25, finish.gradeFrom(start, true), 0);
        assertEquals(50, finish.gradeFrom(start, false), 0);
        assertTrue(Double.isNaN(start.gradeFrom(start, true)));
    }

    @Test
    public void exportOnlyTouchesSelectedTilesAndRollsBack() {
        dimension.addTile(new Tile(-1, 0, -64, 320));
        dimension.addTile(new Tile(0, 0, -64, 320));
        dimension.setAttribute(ROADS, List.of(line), true);
        Terrain original = dimension.getTerrainAt(2, 10);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();
        Road.applyForExport(dimension, Set.of(new Point(0, 0)));
        assertSame(original, dimension.getTerrainAt(-1, 10));
        for (int y = 9; y <= 11; y++) {
            assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(2, y));
        }
        assertSame(original, dimension.getTerrainAt(2, 12));
        assertTrue(dimension.undoChanges());
        assertSame(original, dimension.getTerrainAt(2, 10));
    }

    @Test
    public void styledRoadExportsMarkingsAndLevelsRoadbed() {
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int y = 0; y < Constants.TILE_SIZE; y++) {
                tile.setHeight(x, y, (x == 28 && y == 32) ? 80 : 64 + (y - 32) * 0.125f);
            }
        }
        dimension.addTile(tile);
        Road road = new Road(List.of(new Node(8, 32), new Node(64, 32)), 11,
                Terrain.GREY_STAINED_CLAY, false, Terrain.DIORITE, true, true);
        dimension.setAttribute(ROADS, List.of(road), true);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();

        Road.applyForExport(dimension, null);

        assertSame(Terrain.DIORITE, dimension.getTerrainAt(9, 32));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(12, 32));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(12, 36));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(12, 37));
        assertEquals(64.75f, dimension.getHeightAt(28, 38), 0);
        assertTrue(dimension.getHeightAt(28, 32) < 70);
        assertEquals(dimension.getHeightAt(28, 32), dimension.getHeightAt(28, 37), 0);
        assertTrue(dimension.undoChanges());
        assertEquals(80f, dimension.getHeightAt(28, 32), 0);
    }

    @Test
    public void gradesJoinAtPinnedJunctionAndKeepsSegmentStyles() {
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int y = 0; y < Constants.TILE_SIZE; y++) {
                tile.setHeight(x, y, 64);
            }
        }
        dimension.addTile(tile);
        java.util.UUID junction = java.util.UUID.randomUUID();
        Node join = new Node(40, 40, 72, junction, new Road.Style(7, Terrain.SANDSTONE, Terrain.ANDESITE, false, 2));
        Road main = new Road(List.of(new Node(8, 40, 68, null, null), join, new Node(72, 40, 76, null, null)),
                9, Terrain.GREY_STAINED_CLAY, false, Terrain.DIORITE, true, true, true, 1);
        Road side = new Road(List.of(new Node(40, 10, 68, null, null), new Node(40, 40, 72, junction, null)),
                7, Terrain.COBBLESTONE, false, Terrain.DIORITE, true, true);
        dimension.setAttribute(ROADS, List.of(main, side), true);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();

        Road.applyForExport(dimension, null);

        assertEquals(72, dimension.getHeightAt(40, 40), 0);
        assertEquals(74, dimension.getHeightAt(56, 40), 0);
        assertSame(Terrain.SANDSTONE, dimension.getTerrainAt(56, 40));
        assertSame(Terrain.ANDESITE, dimension.getTerrainAt(56, 42));
        assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(40, 38));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(9, 40));
        assertTrue(dimension.getHeightAt(56, 45) > 64);
        assertEquals(64, dimension.getHeightAt(56, 49), 0);
        assertTrue(dimension.undoChanges());
        assertEquals(64, dimension.getHeightAt(40, 40), 0);
    }

    @Test
    public void exportsRoadDetailsAndKeepsRoundaboutIsland() {
        dimension.addTile(new Tile(0, 0, -64, 320));
        Terrain original = dimension.getTerrainAt(62, 94);
        List<RoadDetail> details = List.of(
                new RoadDetail(RoadDetail.Kind.CROSSWALK, 12.0 / 84, 1, 8),
                new RoadDetail(RoadDetail.Kind.STOP, 24.0 / 84, 1, 4),
                new RoadDetail(RoadDetail.Kind.ARROW, 36.0 / 84, 1, 1),
                new RoadDetail(RoadDetail.Kind.PARKING, 52.0 / 84, 1, 3),
                new RoadDetail(RoadDetail.Kind.ENTRANCE, 72.0 / 84, -1, 5));
        Road street = new Road(List.of(new Node(12, 40).withDetails(details), new Node(96, 40)),
                9, Terrain.GREY_STAINED_CLAY, false, Terrain.ANDESITE, false, false);
        Road ring = Road.roundabout(62, 94, 12, street.defaultStyle(), false, false);
        dimension.setAttribute(ROADS, List.of(street, ring), true);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();

        Road.applyForExport(dimension, null);

        assertSame(Road.MARKING_TERRAIN, dimension.getTerrainAt(24, 37));
        assertSame(Road.MARKING_TERRAIN, dimension.getTerrainAt(36, 41));
        assertSame(Road.MARKING_TERRAIN, dimension.getTerrainAt(48, 42));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(64, 47));
        assertSame(Road.MARKING_TERRAIN, dimension.getTerrainAt(62, 47));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(84, 36));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(84, 31));
        assertSame(Terrain.ANDESITE, dimension.getTerrainAt(92, 36));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(74, 94));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(73, 92));
        assertSame(original, dimension.getTerrainAt(62, 94));
        assertTrue(dimension.undoChanges());
        assertSame(original, dimension.getTerrainAt(74, 94));

        Road moved = street.withNodes(List.of(street.nodes().get(0).at(12, 50), street.nodes().get(1).at(96, 50)));
        assertEquals(50.5, moved.detailGeometry().get(0).anchor().y, 0.0001);
    }

    @Test
    public void insertsPointWithoutRelocatingMarkingsOnStraightRoad() {
        List<RoadDetail> details = List.of(
                new RoadDetail(RoadDetail.Kind.STOP, 0.25, 1, 4),
                new RoadDetail(RoadDetail.Kind.CROSSWALK, 0.75, 1, 6));
        Road.Style override = new Road.Style(11, Terrain.ANDESITE, null, true, 1, 3, Terrain.WHITE_STAINED_CLAY);
        Road street = line.withNodes(List.of(new Node(0, 40, null, null, override, details), new Node(32, 40)));
        Road inserted = street.insertPoint(0, 0.5);

        assertEquals(3, inserted.nodes().size());
        assertEquals(override, inserted.styleAt(1));
        assertEquals(street.detailGeometry().stream().map(RoadDetail.Geometry::anchor).toList(),
                inserted.detailGeometry().stream().map(RoadDetail.Geometry::anchor).toList());
        assertSame(street, street.insertPoint(0, 0));
    }

    @Test
    public void movesAndResizesRoundaboutWithAttachedApproach() {
        java.util.UUID link = java.util.UUID.randomUUID();
        Road ring = Road.roundabout(40, 40, 12, line.defaultStyle(), false, false);
        List<Node> nodes = new java.util.ArrayList<>(ring.nodes());
        nodes.set(0, new Node(52, 40, 76, link, null));
        ring = ring.withNodes(nodes);
        Road approach = line.withNodes(List.of(new Node(70, 40), nodes.get(0)));
        List<Road> roads = Road.replaceLinked(List.of(ring, approach), 0, ring.translate(5, 6));
        assertEquals(new Node(57, 46, 76, link, null), roads.get(1).nodes().get(1));
        roads = Road.replaceLinked(roads, 0, roads.get(0).resizeRoundabout(18));
        assertEquals(63, roads.get(0).nodes().get(0).x());
        assertEquals(roads.get(0).nodes().get(0), roads.get(1).nodes().get(1));
        assertEquals(new Node(70, 40), roads.get(1).nodes().get(0));
    }

    @Test
    public void exportsLaneSeparatorsAndDetailsWithSelectedMaterial() {
        dimension.addTile(new Tile(0, 0, -64, 320));
        RoadDetail detail = new RoadDetail(RoadDetail.Kind.STOP, 0.5, 1, 5);
        Road street = new Road(List.of(new Node(8, 24).withDetails(List.of(detail)), new Node(72, 24)),
                15, Terrain.ANDESITE, false, null, true, false, false, 1, false, 3, Terrain.WHITE_STAINED_CLAY);
        dimension.setAttribute(ROADS, List.of(street), true);
        Road.applyForExport(dimension, null);
        assertSame(Terrain.WHITE_STAINED_CLAY, dimension.getTerrainAt(9, 21));
        assertSame(Terrain.WHITE_STAINED_CLAY, dimension.getTerrainAt(9, 26));
        assertSame(Terrain.ANDESITE, dimension.getTerrainAt(9, 24));
        assertSame(Terrain.WHITE_STAINED_CLAY, dimension.getTerrainAt(40, 25));
    }

    @Test
    public void tunnelKeepsOverlyingTerrainAndHonoursProtectedChunks() {
        var platform = DefaultPlugin.JAVA_ANVIL_1_19;
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int y = 0; y < Constants.TILE_SIZE; y++) {
                tile.setHeight(x, y, (x >= 8 && x < 36) ? 80 : 64);
            }
        }
        tile.setBitLayerValue(ReadOnly.INSTANCE, 32, 32, true);
        dimension.addTile(tile);
        Road tunnel = new Road(List.of(new Node(5, 40), new Node(40, 40)), 7,
                Terrain.ANDESITE, false, null, true, true)
                .withTunnel(new RoadTunnel.Options(5, RoadTunnel.Lining.STONE_BRICKS, true));
        dimension.setAttribute(ROADS, List.of(tunnel), true);
        Road.applyForExport(dimension, null);
        assertEquals(80, dimension.getHeightAt(15, 40), 0);
        assertNotSame(Terrain.ANDESITE, dimension.getTerrainAt(15, 40));

        var chunks = new Chunk[3];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = new MC118AnvilChunk(i, 2, -64, 320);
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 63; y <= 80; y++) {
                        chunks[i].setMaterial(x, y, z, Material.STONE);
                    }
                }
            }
        }
        RoadTunnel.export(dimension, platform, worldForChunks(chunks), new Rectangle(0, 0, 128, 128));
        var chunk = chunks[0];
        assertSame(Material.AIR, chunk.getMaterial(11, 66, 8));
        assertSame(Material.ANDESITE, chunk.getMaterial(11, 64, 8));
        assertSame(Material.GLOWSTONE, chunk.getMaterial(11, 70, 8));
        assertSame(Material.STONE_BRICKS, chunk.getMaterial(11, 66, 12));
        assertSame(Material.STONE, chunk.getMaterial(11, 80, 8));
        assertSame(Material.AIR, chunk.getMaterial(4, 70, 8));
        assertSame(Material.STONE, chunks[2].getMaterial(2, 66, 8));
    }

    @Test
    public void motorwayExportsTwoCarriagewaysAndBreaksRailAtCrossing() {
        var platform = DefaultPlugin.JAVA_ANVIL_1_19;
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int z = 0; z < Constants.TILE_SIZE; z++) {
                tile.setHeight(x, z, x < 15 ? 64 : 65);
            }
        }
        dimension.addTile(tile);
        Road.Style motorwayStyle = new Road.Style(11, Terrain.ANDESITE, Terrain.GRAVEL, true, 1, 2, Terrain.DIORITE);
        Road motorway = new Road(List.of(new Node(8, 40), new Node(104, 40)), 11, Terrain.ANDESITE, false)
                .withMotorway(new RoadMotorway.Options(5, Terrain.GRASS, true), motorwayStyle);
        Road crossing = new Road(List.of(new Node(24, 10), new Node(24, 75)), 3, Terrain.COBBLESTONE, false);
        dimension.setAttribute(ROADS, List.of(motorway, crossing), true);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();
        Road.applyForExport(dimension, null);

        assertSame(Terrain.GRASS, dimension.getTerrainAt(9, 40));
        assertSame(Terrain.ANDESITE, dimension.getTerrainAt(9, 34));
        assertSame(Terrain.ANDESITE, dimension.getTerrainAt(9, 46));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(9, 32));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(9, 48));
        assertSame(Terrain.GRAVEL, dimension.getTerrainAt(9, 53));
        assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(24, 40));

        Chunk[] chunks = {new MC118AnvilChunk(0, 2, -64, 320), new MC118AnvilChunk(1, 2, -64, 320)};
        RoadMotorway.exportBarriers(dimension, platform, worldForChunks(chunks), new Rectangle(0, 0, 32, 64));
        assertTrue(chunks[0].getMaterial(10, 65, 8).isNamed(Material.IRON_BARS.name));
        assertTrue(chunks[0].getMaterial(10, 65, 8).is(Material.EAST));
        assertTrue(chunks[0].getMaterial(14, 66, 8).is(Material.EAST));
        assertSame(Material.AIR, chunks[1].getMaterial(8, 66, 8));
        assertTrue(dimension.undoChanges());
        assertNotSame(Terrain.ANDESITE, dimension.getTerrainAt(9, 34));
    }

    private MinecraftWorld worldForChunks(Chunk[] chunks) {
        return (MinecraftWorld) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {MinecraftWorld.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getChunkForEditing" -> {
                        int x = (int) args[0], z = (int) args[1];
                        yield z == 2 && x >= 0 && x < chunks.length ? chunks[x] : null;
                    }
                    case "getMinHeight" -> chunks[0].getMinHeight();
                    case "getMaxHeight" -> chunks[0].getMaxHeight();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    public void automaticRouteGoesAroundSteepGround() {
        addRoutingTerrain(2, (x, y) -> x >= 60 && x <= 100 && y >= 48 && y <= 80 ? 100 : 64, false);
        Node start = new Node(16, 64), finish = new Node(148, 64);
        dimension.registerUndoManager(new UndoManager());
        Dimension snapshot = dimension.getSnapshot();
        RoadPlanner.Result result = RoadPlanner.plan(snapshot, start, finish,
                new RoadPlanner.Options(15, true, 7), () -> false);
        assertEquals(start, result.points().get(0));
        assertEquals(finish, result.points().get(result.points().size() - 1));
        assertTrue("The route goes around the ridge",
                result.points().stream().anyMatch(node -> node.y() <= 44 || node.y() >= 84));
        Road road = new Road(result.points(), 7, Terrain.STONE, result.curved());
        double[] xy = new double[6];
        double lastX = 0, lastY = 0;
        for (var it = road.path().getPathIterator(null, 0.2); !it.isDone(); it.next()) {
            if (it.currentSegment(xy) == java.awt.geom.PathIterator.SEG_LINETO) {
                int samples = Math.max(1, (int) Math.ceil(Math.hypot(xy[0] - lastX, xy[1] - lastY)));
                for (int i = 1; i <= samples; i++) {
                    int x = (int) Math.floor(lastX + (xy[0] - lastX) * i / samples);
                    int y = (int) Math.floor(lastY + (xy[1] - lastY) * i / samples);
                    assertEquals(64, dimension.getIntHeightAt(x, y));
                }
            }
            lastX = xy[0];
            lastY = xy[1];
        }
    }

    @Test
    public void automaticRouteAddsGentleBendsWhenAsked() {
        addRoutingTerrain(3, (x, y) -> 64, false);
        Node start = new Node(24, 64), finish = new Node(328, 64);
        RoadPlanner.Result winding = RoadPlanner.plan(dimension, start, finish,
                new RoadPlanner.Options(15, true, 9), () -> false);
        RoadPlanner.Result straight = RoadPlanner.plan(dimension, start, finish,
                new RoadPlanner.Options(15, false, 9), () -> false);
        assertEquals(start, winding.points().get(0));
        assertEquals(finish, winding.points().get(winding.points().size() - 1));
        assertTrue(winding.curved());
        assertTrue(winding.points().stream().anyMatch(node -> Math.abs(node.y() - 64) >= 5));
        assertTrue(straight.points().stream().allMatch(node -> node.y() == 64));
        double length = 0;
        for (int i = 1; i < winding.points().size(); i++) {
            Node a = winding.points().get(i - 1), b = winding.points().get(i);
            length += Math.hypot(b.x() - a.x(), b.y() - a.y());
        }
        assertTrue(length < 350);
    }

    @Test
    public void automaticRouteAvoidsWaterWhenThereIsNoDryConnection() {
        addRoutingTerrain(1, (x, y) -> 64, true);
        RoadPlanner.Options options = new RoadPlanner.Options(15, true, 5);
        dimension.registerUndoManager(new UndoManager());
        assertTrue(RoadPlanner.plan(dimension.getSnapshot(), new Node(12, 64), new Node(108, 64),
                options, () -> false).points().isEmpty());
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> RoadPlanner.plan(dimension, new Node(12, 64), new Node(108, 64), options, () -> true));
    }

    @Test
    public void automaticNetworkConnectsWaypointsWithOnlyNecessaryLinks() {
        addRoutingTerrain(2, (x, y) -> 64, false);
        List<Node> points = List.of(new Node(16, 25), new Node(52, 25), new Node(96, 25), new Node(96, 73));
        var searched = new java.util.concurrent.atomic.AtomicInteger();
        List<RoadNetworkPlanner.Link> links = RoadNetworkPlanner.plan(dimension, points,
                new RoadPlanner.Options(15, false, 5), () -> false, searched::set);
        assertEquals(3, links.size());
        assertEquals(1, RoadNetworkPlanner.groups(points.size(), links));
        assertEquals(List.of("0-1", "1-2", "2-3"),
                links.stream().map(link -> link.from() + "-" + link.to()).toList());
        assertTrue("No need to search the longer pairs", searched.get() < 6);
    }

    @Test
    public void automaticNetworkKeepsSeparateGroupsAcrossWater() {
        addRoutingTerrain(1, (x, y) -> 64, true);
        List<Node> points = List.of(new Node(17, 26), new Node(41, 90), new Node(90, 43), new Node(104, 96));
        List<RoadNetworkPlanner.Link> links = RoadNetworkPlanner.plan(dimension, points,
                new RoadPlanner.Options(15, false, 5), () -> false, count -> {});
        assertEquals(2, links.size());
        assertEquals(2, RoadNetworkPlanner.groups(points.size(), links));
        assertTrue(links.stream().noneMatch(link -> link.from() < 2 && link.to() >= 2));
    }

    @Test
    public void automaticNetworkSharesApproachAndRetainsLinksAfterPreviewRemoval() {
        Node a = new Node(8, 40), b = new Node(75, 40), c = new Node(40, 70);
        Node branch = new Node(40, 40);
        var first = new RoadNetworkPlanner.Link(0, 1, new RoadPlanner.Result(List.of(a, b), false, 67));
        var second = new RoadNetworkPlanner.Link(0, 2, new RoadPlanner.Result(List.of(a, branch, c), false, 62));
        List<Road> joined = RoadNetworkPlanner.assemble(List.of(first, second), line.defaultStyle(), false, null);
        assertEquals(2, joined.size());
        Node junction = joined.get(0).nodes().get(1);
        assertNotNull(junction.junction());
        assertEquals(junction, joined.get(1).nodes().get(0));
        assertEquals(40, junction.x());
        assertEquals(40, junction.y());
        assertEquals(c, joined.get(1).nodes().get(1));
        List<Road> retained = RoadNetworkPlanner.assemble(List.of(second), line.defaultStyle(), false, null);
        assertEquals(List.of(a, branch, c), retained.get(0).nodes());
        assertEquals(2, RoadNetworkPlanner.groups(3, List.of(second)));
    }

    @Test
    public void networkLinkGoesThroughViaPointAndAvoidsZone() {
        addRoutingTerrain(2, (x, y) -> 64, false);
        Node start = new Node(20, 64), finish = new Node(176, 64), via = new Node(112, 90);
        List<Node> points = List.of(start, finish);
        var zone = new RoadPlanner.Zone(64, 45, 98, 76);
        var guidance = new RoadPlanner.Guidance(List.of(zone), List.of());
        var link = new RoadNetworkPlanner.Link(0, 1, RoadNetworkPlanner.UNREACHABLE, List.of(via));
        var routed = RoadNetworkPlanner.recalculate(dimension, points, link,
                new RoadPlanner.Options(15, false, 5), guidance, () -> false);
        assertTrue(routed.available());
        List<Node> route = routed.route().points();
        assertEquals(start, route.get(0));
        assertEquals(finish, route.get(route.size() - 1));
        assertTrue(route.contains(via));
        var obstacle = new java.awt.geom.Rectangle2D.Double(64, 45, 35, 32);
        for (int i = 1; i < route.size(); i++) {
            Node a = route.get(i - 1), b = route.get(i);
            assertFalse(obstacle.intersectsLine(a.x(), a.y(), b.x(), b.y()));
        }
    }

    @Test
    public void networkCanReuseExistingRoadWithoutAddingDuplicate() {
        addRoutingTerrain(1, (x, y) -> 64, false);
        Road existing = line.withNodes(List.of(new Node(8, 40), new Node(108, 40)));
        var roads = List.of(existing);
        var guidance = new RoadPlanner.Guidance(List.of(), roads);
        List<RoadNetworkPlanner.Link> links = RoadNetworkPlanner.plan(dimension,
                List.of(new Node(20, 40), new Node(92, 40)), new RoadPlanner.Options(15, false, 3),
                guidance, () -> false, count -> {});
        assertEquals(1, links.size());
        assertTrue(links.get(0).route().cost() < 72);
        assertEquals(roads, RoadNetworkPlanner.assemble(links, existing.defaultStyle(), false, null, roads, true));
    }

    @Test
    public void rampOpensOnlyTheOutsideMarkingOfItsCarriageway() {
        addRoutingTerrain(1, (x, y) -> 64, false);
        var junction = java.util.UUID.randomUUID();
        Node merge = new Node(56, 40, null, junction, null);
        Road.Style motorwayStyle = new Road.Style(11, Terrain.ANDESITE, Terrain.GRAVEL, true, 1, 2, Terrain.DIORITE);
        Road motorway = new Road(List.of(new Node(8, 40), merge, new Node(112, 40)), 11, Terrain.ANDESITE, false)
                .withMotorway(new RoadMotorway.Options(5, Terrain.GRASS, true), motorwayStyle);
        Road ramp = new Road(List.of(new Node(28, 72), merge), 5, Terrain.COBBLESTONE, false)
                .withStructures(new RoadStructures.Options(false, null, new RoadRamp.Options(1, true, 24)));
        List<Road> roads = List.of(motorway, ramp);
        var layout = RoadRamp.layout(roads);
        assertTrue(layout.tapers().get(1).outer().contains(62.5, 54.5));
        assertFalse(layout.tapers().get(1).outer().contains(62.5, 28.5));
        assertFalse(layout.crossings().get(0).contains(62.5, 40.5));
        Road exit = ramp.withStructures(new RoadStructures.Options(false, null, new RoadRamp.Options(1, false, 24)));
        java.awt.Shape exitTaper = RoadRamp.layout(List.of(motorway, exit)).tapers().get(1).outer();
        assertTrue(exitTaper.contains(50.5, 54.5));
        assertFalse(exitTaper.contains(62.5, 54.5));
        dimension.setAttribute(ROADS, roads, true);
        Road.applyForExport(dimension, null);
        assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(62, 52));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(62, 28));
        assertSame(Terrain.GRASS, dimension.getTerrainAt(62, 40));
    }

    @Test
    public void halfStepsUseBottomSlabsOnlyAtIntermediateHeights() {
        addRoutingTerrain(1, (x, y) -> 64, false);
        dimension.getTileForEditing(0, 0).setHeight(11, 40, 64.5f);
        var slabRoad = new Road(List.of(new Node(8, 40), new Node(42, 40)), 5, Terrain.COBBLESTONE, false)
                .withStructures(new RoadStructures.Options(true, null, null));
        dimension.setAttribute(ROADS, List.of(slabRoad), true);
        Road.applyForExport(dimension, null);
        Chunk chunk = new MC118AnvilChunk(0, 2, -64, 320);
        chunk.setMaterial(11, 65, 8, Material.COBBLESTONE);
        chunk.setMaterial(13, 64, 8, Material.COBBLESTONE);
        RoadStructures.export(dimension, DefaultPlugin.JAVA_ANVIL_1_19, worldForChunks(new Chunk[] {chunk}),
                new Rectangle(0, 0, 128, 128));
        assertEquals("minecraft:cobblestone_slab", chunk.getMaterial(11, 65, 8).name);
        assertEquals("bottom", chunk.getMaterial(11, 65, 8).getProperty(Material.TYPE));
        assertSame(Material.COBBLESTONE, chunk.getMaterial(13, 64, 8));
        assertSame(Material.AIR, chunk.getMaterial(13, 65, 8));
    }

    @Test
    public void bridgeSpansWaterAndDoesNotPlaceAPierThroughARoadBelow() {
        addRoutingTerrain(1, (x, y) -> 64, false);
        Road bridge = new Road(List.of(new Node(8, 40), new Node(64, 40)), 7, Terrain.ANDESITE, false)
                .withStructures(new RoadStructures.Options(false, new RoadStructures.Bridge(75, 12, true), null));
        Road under = new Road(List.of(new Node(32, 33), new Node(32, 48)), 3, Terrain.COBBLESTONE, false);
        dimension.setAttribute(ROADS, List.of(bridge, under), true);
        Road.applyForExport(dimension, null);
        assertNotSame(Terrain.ANDESITE, dimension.getTerrainAt(38, 40));
        assertEquals(64, dimension.getIntHeightAt(38, 40));
        Chunk[] chunks = {new MC118AnvilChunk(0, 2, -64, 320), new MC118AnvilChunk(1, 2, -64, 320),
                new MC118AnvilChunk(2, 2, -64, 320), new MC118AnvilChunk(3, 2, -64, 320)};
        Chunk centre = chunks[2];
        centre.setMaterial(6, 65, 8, Material.WATER);
        centre.setMaterial(0, 64, 8, Material.COBBLESTONE);
        RoadStructures.export(dimension, DefaultPlugin.JAVA_ANVIL_1_19, worldForChunks(chunks),
                new Rectangle(0, 0, 128, 128));
        assertSame(Material.ANDESITE, centre.getMaterial(6, 75, 8));
        assertSame(Material.STONE_BRICKS, centre.getMaterial(6, 76, 11));
        assertSame(Material.WATER, centre.getMaterial(6, 65, 8));
        assertSame(Material.COBBLESTONE, centre.getMaterial(0, 64, 8));
        assertSame(Material.AIR, centre.getMaterial(0, 70, 8));
        assertSame(Material.STONE_BRICKS, centre.getMaterial(12, 70, 8));
    }

    @Test
    public void automaticBridgeApproachesRespectGradeAndJoinAnExistingRoad() {
        addRoutingTerrain(3, (x, y) -> 64, false);
        Road bridge = new Road(List.of(new Node(100, 64), new Node(200, 64)), 7, Terrain.COBBLESTONE, false)
                .withStructures(new RoadStructures.Options(false, new RoadStructures.Bridge(72, 0, true), null));
        Road destination = line.withNodes(List.of(new Node(280, 64), new Node(340, 64)));
        List<Road> roads = List.of(bridge, destination);
        dimension.registerUndoManager(new UndoManager());
        Dimension snapshot = dimension.getSnapshot();
        var result = RoadApproaches.plan(snapshot, roads, 0, new RoadApproaches.Options(10, 104));
        assertEquals(2, result.size());
        for (var approach : result) {
            assertEquals(RoadApproaches.Status.READY, approach.status());
            assertTrue(approach.grade() <= 10);
            assertEquals(Integer.valueOf(72), approach.road().nodes().get(0).elevation());
        }
        assertEquals(1, result.get(1).destinationRoad());
        var applied = RoadApproaches.apply(roads, 0, result);
        assertEquals(4, applied.size());
        assertEquals(applied.get(0).nodes().get(0).junction(), applied.get(2).nodes().get(0).junction());
        var last = applied.get(3).nodeAt(applied.get(3).segmentCount());
        assertEquals(applied.get(1).nodes().get(0).junction(), last.junction());
        assertNotNull(last.junction());
        assertTrue(RoadApproaches.plan(snapshot, applied, 0, new RoadApproaches.Options(10, 104)).stream()
                .allMatch(a -> a.status() == RoadApproaches.Status.ALREADY_LINKED));
        assertNull(bridge.nodes().get(0).junction());
    }

    @Test
    public void automaticTunnelApproachKeepsPinnedFloorAndReportsShortSearch() {
        addRoutingTerrain(3, (x, y) -> 64, false);
        Road tunnel = new Road(List.of(new Node(100, 64, 59, null, null), new Node(200, 64)), 7, Terrain.COBBLESTONE, false)
                .withTunnel(new RoadTunnel.Options(5, RoadTunnel.Lining.STONE_BRICKS, true));
        List<Road> roads = List.of(tunnel);
        var shortSearch = RoadApproaches.plan(dimension, roads, 0, new RoadApproaches.Options(8, 24));
        assertEquals(RoadApproaches.Status.UNREACHABLE, shortSearch.get(0).status());
        var result = RoadApproaches.plan(dimension, roads, 0, new RoadApproaches.Options(8, 88));
        assertEquals(RoadApproaches.Status.READY, result.get(0).status());
        assertEquals(Integer.valueOf(59), result.get(0).road().nodes().get(0).elevation());
        assertTrue(result.get(0).grade() <= 8);
    }

    private void addRoutingTerrain(int tileCount, java.util.function.IntBinaryOperator height, boolean waterBarrier) {
        for (int tileX = 0; tileX < tileCount; tileX++) {
            Tile tile = new Tile(tileX, 0, -64, 320);
            for (int x = 0; x < Constants.TILE_SIZE; x++) {
                int worldX = tileX * Constants.TILE_SIZE + x;
                for (int y = 0; y < Constants.TILE_SIZE; y++) {
                    tile.setHeight(x, y, height.applyAsInt(worldX, y));
                    tile.setWaterLevel(x, y, waterBarrier && worldX >= 60 && worldX < 68 ? 67 : 62);
                }
            }
            dimension.addTile(tile);
        }
    }

    @Test
    public void editUndoRedoAndSave() throws Exception {
        UndoManager history = new UndoManager();
        dimension.registerUndoManager(history);
        dimension.armSavePoint();
        dimension.setAttribute(ROADS, List.of(line), true);
        dimension.armSavePoint();
        Road bend = new Road(List.of(new Node(0, 0), new Node(10, 10, 70, java.util.UUID.randomUUID(),
                new Road.Style(9, Terrain.SANDSTONE, Terrain.ANDESITE, false, 3),
                List.of(new RoadDetail(RoadDetail.Kind.STOP, 0.5, 1, 3))),
                new Node(20, 0)), 5, Terrain.GRAVEL, true, Terrain.ANDESITE, true, true)
                .withTunnel(new RoadTunnel.Options(6, RoadTunnel.Lining.SANDSTONE, false));
        dimension.setAttribute(ROADS, List.of(bend), true);
        assertTrue(history.undo());
        assertEquals(List.of(line), dimension.getAttribute(ROADS));
        assertTrue(history.redo());
        assertEquals(List.of(bend), dimension.getAttribute(ROADS));
        assertTrue(bend.stroke().createStrokedShape(bend.path()).contains(10.5, 10.5));
        assertFalse(new java.awt.BasicStroke(1).createStrokedShape(bend.path()).contains(5.5, 5.5));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ObjectOutputStream stream = new ObjectOutputStream(out)) {
            stream.writeObject(dimension.getWorld());
        }
        try (ObjectInputStream stream = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            World2 world = (World2) stream.readObject();
            assertEquals(List.of(bend), world.getDimension(NORMAL_DETAIL).getAttribute(ROADS));
        }
    }
}
