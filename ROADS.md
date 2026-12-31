# Editable roads

Choose **Roads** (the winding road icon) in **Tools**. Click the map to place the first point, then click again to draw a segment. Each further click extends the road from its last point.

- Drag any point to reshape its road. Right-click a point to remove it. Hold Shift while clicking to place a point close to another one.
- Click a point to select its road. In **Tool Settings**, turn on **Curved** to smooth the whole road through its points. With two points the road stays straight.
- Use **Apply preset…** for a village street with a pale surface and stone edges, a dark two-lane road with light edge lines and a dashed centre, or a country road with gravel shoulders.
- Adjust the total width (1–64 blocks), surface, edge and dashed centre line independently. Edges default to one block per side and leave at least one block for the roadway. Use diorite for a light painted effect, or gravel and stone for shoulders.
- Choose **New** to leave the current road in place and start another. **Delete** removes the selected road. Undo and redo apply to road edits.

Roads are saved per dimension in the world file. The editor previews the plan view. On export, **Smooth roadbed** reduces short bumps and levels the width of the road to the elevation of its smoothed centreline. The presets enable it by default. Larger slopes and the usual Minecraft block steps can remain. The roadbed follows the pavement footprint. Water and vegetation remain in place. At crossings the most recently created road supplies the surface.

## Elevation, connections and segments

- Click a point and choose **Point Y…** to pin its Minecraft elevation, or select **Automatic** to clear the pin. The roadbed follows a linearly interpolated grade between pins. **Profile…** shows the ground and planned roadbed along the selected route. **Blend roadside slopes** grades a four-block band outside the pavement when grading is active.
- **Ctrl-click** another road to start or extend the current road with a shared junction. A connection in the middle of a segment inserts a point there. Cyan handles identify linked points. Moving or pinning a linked point updates all roads sharing it. At-grade overlaps omit edge strips and dashed markings inside the intersection.
- Select a point and enable **Selected segment only** to style the segment from that point toward the next one. Its width, surface, edge material, edge width and dashed centre line can override the road defaults. Increase the edge width for a flat sidewalk or a wider shoulder. **Reset segment style** restores the road defaults for that segment.
