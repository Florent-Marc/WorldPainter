# Editable roads

Choose **Roads** (the winding road icon) in **Tools**. Click the map to place the first point, then click again to draw a segment. Each further click extends the road from its last point.

- Drag any point to reshape its road. Right-click a point to remove it. Hold Shift while clicking to place a point close to another one.
- Click a point to select its road. In **Tool Settings**, turn on **Curved** to smooth the whole road through its points. With two points the road stays straight.
- Use **Apply preset…** for a village street with a pale surface and stone edges, a dark two-lane road with light edge lines and a dashed centre, or a country road with gravel shoulders.
- Adjust the total width (1–64 blocks), surface, edge and lane markings independently. Edges default to one block per side and leave at least one block for the roadway. Use diorite for a light painted effect, or gravel and stone for shoulders.
- Choose **New** to leave the current road in place and start another. **Delete** removes the selected road. Undo and redo apply to road edits.

Roads are saved per dimension in the world file. The editor previews the plan view. On export, **Smooth roadbed** reduces short bumps and levels the width of the road to the elevation of its smoothed centreline. The presets enable it by default. Larger slopes and the usual Minecraft block steps can remain. The roadbed follows the pavement footprint. Water and vegetation remain in place. At crossings the most recently created road supplies the surface.

## Elevation, connections and segments

- Click a point and choose **Point Y…** to pin its Minecraft elevation, or select **Automatic** to clear the pin. The roadbed follows a linearly interpolated grade between pins. **Profile…** shows the ground and planned roadbed along the selected route. **Blend roadside slopes** grades a four-block band outside the pavement when grading is active.
- **Ctrl-click** another road to start or extend the current road with a shared junction. A connection in the middle of a segment inserts a point there. Cyan handles identify linked points. Moving or pinning a linked point updates all roads sharing it. At-grade overlaps omit edge strips and dashed markings inside the intersection.
- Select a point and enable **Selected segment only** to style the segment from that point toward the next one. Its width, surface, edge material, edge width, lane count and markings can override the road defaults. Increase the edge width for a flat sidewalk or a wider shoulder. **Reset segment style** restores the road defaults for that segment.

## Markings, parking and roundabouts

- In **Place**, choose **Pedestrian crossing**, **Stop line** or **Direction arrow**, then click a road. The marking follows the selected segment, using one direction on each side for arrows. Click on the side you want for a stop line or arrow. **Size** controls crossing and stop-line width in blocks.
- Choose **Parking bays** or **Driveway** and click on the wanted side. **Size** sets the number of bays or the driveway width. The tool paves the area and opens the roadside strip. Parking bays use three-block spacing and extend five blocks past the road edge. Driveways extend six blocks. Use a straight or gently curved stretch for longer parking rows.
- Right-click a marking or paved area in a placement mode to remove it. Select **Edit road** to return to moving points.
- Choose **Roundabout**, set the radius in blocks, then click the centre. The tool creates a closed road with an unpaved island and editable points. The radius is increased if needed to fit the road width. Use **New**, then **Ctrl-click** the ring to connect each approaching road. Set the approach styles and add markings with the same controls as for ordinary roads.

## Faster editing and lane styles

- In **Edit road**, **Ctrl+Shift-click** a segment to insert a point. Existing markings are projected back onto the resulting segments. They keep their location on straight, block-aligned roads. A curved road can shift slightly when the new point changes its shape.
- **Shift-drag** a roundabout to move the entire ring. Select the ring and use **Roundabout radius…** to resize it. Linked approaches follow the moved junctions. Undo reverses each change in one step.
- Set **Lanes** to 1–8 and enable **Dashed lane separators** to mark the lanes. Width expands when needed to fit the chosen lanes and edges. The same settings apply to a single segment when **Selected segment only** is enabled.
- **Surface** selects the pavement terrain and **Marking** selects the terrain used for all road paint, including crossings and parking. Both pickers include configured custom terrains. To use a specific Minecraft block, create a custom terrain with that single block and select it in the road tool.

## Road tunnels

- Draw an open road and choose **Tunnel…**. The first and last points are its portals. Set the clear height, lining and optional ceiling lights. Use **Tunnel settings…** to change the settings or clear **Underground road** to restore a surface road.
- The dashed purple trace marks a tunnel on the map. **Profile…** shows the planned roof and warns where the centreline has less than one block of cover. Exposed roof near the portals is expected. Use **Point Y…** to set the floor elevation where required, and position both portals at the foot of the slope.
- The tunnel follows the road's grade, with the road surface and lane markings on its floor. It uses a rectangular bore, lined walls and roof, and a short open cut at each mouth. Connect surface approaches at the portal points.
- Choose a route away from water and other tunnels at the same elevation. The tunnel does not drain water or route itself around underground structures. Roadside parking and driveways apply to surface roads.

## Motorways

- Choose **Motorway…** before drawing, or select an open surface road and convert it. The same points control both carriageways. **Motorway settings…** changes the median width, median terrain and optional iron barrier, or returns the route to a single carriageway.
- **Width** and **Lanes** apply per direction. The motorway dialog offers one to eight lanes per side and a median of 1–24 blocks, with a minimum of three blocks when a barrier is enabled. The ordinary surface, edge and marking selectors apply to both sides. Segment style overrides still apply.
- Enable **Dashed lane separators** for dashed lane dividers and solid shoulder lines on both carriageways. A crossing interrupts the median, barrier and lane markings. Ramps and grade-separated interchanges can be drawn separately.
- Use broad curves, especially with a wide median or several lanes. The motorway is a surface road. Parking bays, driveways, roundabout and tunnel settings apply to other roads.

## Automatic road routing

- Choose **Auto route…**, set the preferred grade and whether to avoid long straights, then click the start and finish. The search runs in the background. Right-click to cancel or change the start point.
- The planner favours a short route across dry terrain, avoiding missing or protected areas and penalising steep ground. It samples the route's centre and sides within a search area around the endpoints. **Avoid long straights** gives a soft preference to broad bends where terrain permits them.
- The result is a new road with editable points and **Smooth roadbed** enabled. It uses the current road style, including motorway settings when selected. The tool uses curves when they remain close to the assessed route. It falls back to straight segments if smoothing would cut across unsuitable terrain.
- The preferred grade is a target. Some short stretches may be steeper. Use **Profile…** to review them before export. If the search finds no dry connection, try moving the endpoints or splitting the trip into shorter parts. It does not create bridges or tunnels automatically.

## Automatic road networks

- Choose **Auto network…**, then click the map to place 2–16 numbered waypoints. Right-click a waypoint to remove it. Select **Preview** to search with the same terrain and grade settings as automatic routes.
- Only the links needed to connect the waypoints are proposed when a dry connection exists. The search compares terrain costs between candidate pairs. It can reuse a common approach and create an editable junction where a branch leaves it. Unreachable waypoints remain in separate groups.
- Click a proposed link to disable or restore it, or use **Links…** to select links by waypoint number. Teal shows the retained roads and dashed amber shows disabled links. **Apply** adds the retained network as one undoable edit. Its roads and shared junctions can be edited after saving and reopening.

You can refine a network before clicking **Apply**.

- In **Points and links**, drag a numbered point to recalculate just the links attached to it. Other links keep their alignment and enabled state.
- In **Add link**, click two waypoint numbers to request an extra connection or restore a disabled one.
- In **Via points**, click a link and then add up to eight mandatory points in order, from its lower waypoint number to its higher one. Right-click to clear the selected link's via points.
- In **Avoid area**, drag a rectangle to keep the road corridor out of it. Right-click inside to remove it. Unreachable links are shown in red and excluded from export.
- **Reuse existing roads** favours compatible surface roads and can reuse a matching approach or a whole matching link. Compatibility requires the same road type and sufficient width. A matching existing road keeps its style.

## Motorway ramps, half steps and bridges

- To make a ramp, draw an ordinary approach road towards the motorway, select it and choose **Ramp…**. Pick entry or exit and set the taper length. Click the motorway on the same side as the approach, with room for the taper. The tool uses right-hand traffic. It opens the outside marking along the selected carriageway and keeps the central reserve clear. Use **Ramp settings…** to change the connection or detach it.
- **Half-block steps** uses matching bottom slabs at intermediate elevations on surface roads exported to modern named-block Minecraft formats. Cobblestone, stone, andesite and sandstone are among the supported surfaces. Paint and materials without a matching slab keep their full blocks. Very steep sections can still have whole-block steps.
- To make a bridge, draw an ordinary road for the span and choose **Bridge…**. Its first and last points mark the ends. Enter the deck block Y and choose optional railings and pier spacing. The profile shows where ground reaches the deck. Export builds above the existing terrain and skips piers that would intersect a surface road. Draw the approach roads separately and connect them at the bridge ends.

## Automatic approaches and local 3D inspection

- Select a bridge or tunnel and choose **Auto approaches…**. Set a maximum grade and search length. The tool looks outward from each end, chooses a dry approach at the correct deck or floor elevation and can join an existing surface road endpoint. Linked ends are listed separately. It reports an end that cannot be reached within the chosen limits.
- Before applying, review the length and grade of each approach and choose which ones to add. The approaches become ordinary editable roads, linked to the bridge or tunnel ends. The changes form one undoable edit.
- Select an editable road and choose **3D preview…**. Start at its first point, middle or last point. **Road level** returns to the starting position and **Overview** gives an elevated view. Use the controls or arrow keys to move and turn, and Page Up or Page Down to change altitude.
- The preview builds a local area in memory from the base terrain, water and road blocks. It shows the deck, piers, tunnel interior, ramps and supported half slabs. It uses simplified block shapes and lighting. Custom objects and other layer exporters are outside the preview.

### Live grades and roundabout entrances

Select a route with at least two points and open **Profile…**. Keep the
window open while moving points on the map. The chart and map highlight
sections above the chosen grade in red. The warning uses the planned
roadbed on graded roads and the terrain on roads that follow the surface.

Drag a linked roundabout entrance to move it along the ring. All roads
sharing the entrance follow it, and the pavement, borders, and lane
markings update with the new crossing in the editor and export. Use
Shift-drag to move the entire roundabout with its entrances.

### Roadsides, junction markings and bend radius

- **Roadsides…** sets the width and material of shoulders, sidewalks and
  ditches on the left and right when looking from start to finish. A width
  of zero disables a band. Sidewalks rise one block and ditches drop two
  blocks. **Selected segment only** lets adjacent segments use different
  profiles, with a taper wherever the widths change.
- **Junction…** sets the markings at each linked end of a surface road.
  Choose a stop or yield line, a pedestrian crossing and an arrow for each
  incoming lane. Lane numbering starts at the centreline. The editor
  rebuilds the marks when the junction moves. Short approaches only get
  the marks that fit before the crossing.
- **Bends…** sets a minimum radius in blocks. Tight segments on the selected
  road are highlighted in pink. **Suggest smoother route** previews a
  candidate while keeping endpoints, junctions and pinned elevations in
  place. The review shows any bends that still fall below the limit.

### Retaining walls

Open **Roadsides…** on a surface road and choose a **Retaining wall
thickness** from one to four blocks and a material on either side. Use
zero to disable a wall. Walls follow the outer edge of the shoulder,
sidewalk and ditch, and span the height difference between the graded
roadside and adjacent ground. They work on raised and cut sections, and
leave room where another road or a paved driveway crosses the wall.

Use **Point Y…** to pin the road elevation if needed. Enable **Blend
roadside slopes** for a graded transition on the side without a wall.
The map shows the potential wall footprint, and **3D preview…** shows
the blocks that the Minecraft export places where the ground changes
height. These settings are stored with the road or selected segment.

### Hill switchbacks

Use **Switchbacks…**, then click the start and finish on dry ground.
Set the maximum grade, minimum bend radius and how far the search may
range sideways. The tool compares rounded traverses and grades the
road between the two ground elevations. Orange marks cuts and blue
marks fill in the review. The settings constrain the proposed roadway.
If no candidate fits, change the endpoints or expand the search.
Accepting the preview creates an ordinary editable road with pinned
end elevations. Use **Roadsides…** to add retaining walls where needed.
