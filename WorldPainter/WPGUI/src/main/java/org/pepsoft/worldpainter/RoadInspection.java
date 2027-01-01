package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.UnaryOperator;

/** Local first-person and aerial views of the in-memory road blocks. */
final class RoadInspection extends JPanel {
    static void open(WorldPainter view, Dimension terrain, List<Road> roads, int selected, double station) {
        Window owner = SwingUtilities.getWindowAncestor(view);
        JDialog dialog = new JDialog(owner, "Road 3D preview", Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JLabel loading = new JLabel("Building local preview…", SwingConstants.CENTER);
        loading.setPreferredSize(new java.awt.Dimension(560, 335));
        dialog.add(loading);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        ColourScheme colours = view.getColourScheme();
        SwingWorker<RoadPreview.Scene, Void> worker = new SwingWorker<>() {
            @Override protected RoadPreview.Scene doInBackground() {
                return RoadPreview.build(terrain, roads, selected, station, colours, this::isCancelled);
            }

            @Override protected void done() {
                if (!dialog.isDisplayable() || isCancelled()) {
                    return;
                }
                try {
                    RoadInspection inspection = new RoadInspection(get());
                    dialog.setContentPane(inspection);
                    dialog.pack();
                    inspection.requestFocusInWindow();
                    dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                        @Override public void windowClosed(java.awt.event.WindowEvent e) {
                            inspection.cancelFrame();
                        }
                    });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    org.slf4j.LoggerFactory.getLogger(RoadInspection.class).error("Road preview failed", e.getCause());
                    loading.setText("Could not build the local preview");
                }
            }
        };
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) {
                worker.cancel(true);
            }
        });
        dialog.setVisible(true);
        worker.execute();
    }

    private RoadInspection(RoadPreview.Scene scene) {
        super(new BorderLayout());
        this.scene = scene;
        camera = scene.start();
        canvas.setPreferredSize(new java.awt.Dimension(560, 335));
        add(canvas, BorderLayout.CENTER);
        JPanel controls = new JPanel(new GridLayout(2, 5, 3, 3));
        button(controls, "Forward", () -> advance(3));
        button(controls, "Back", () -> advance(-3));
        button(controls, "Turn left", () -> rotate(-Math.PI / 10));
        button(controls, "Turn right", () -> rotate(Math.PI / 10));
        button(controls, "Look up", () -> tilt(0.18));
        button(controls, "Higher", () -> raise(3));
        button(controls, "Lower", () -> raise(-3));
        button(controls, "Road level", () -> setCamera(ignored -> scene.start()));
        button(controls, "Overview", this::overview);
        button(controls, "Look down", () -> tilt(-0.18));
        add(controls, BorderLayout.SOUTH);
        bind("UP", () -> advance(3));
        bind("DOWN", () -> advance(-3));
        bind("LEFT", () -> rotate(-Math.PI / 10));
        bind("RIGHT", () -> rotate(Math.PI / 10));
        bind("PAGE_UP", () -> raise(3));
        bind("PAGE_DOWN", () -> raise(-3));
        requestFrame();
    }

    private void button(JPanel panel, String text, Runnable action) {
        JButton button = new JButton(text);
        button.addActionListener(e -> action.run());
        panel.add(button);
    }

    private void bind(String name, Runnable action) {
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(name), name);
        getActionMap().put(name, new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                action.run();
            }
        });
    }

    private void advance(double distance) {
        setCamera(c -> new RoadPreview.Camera(c.x() + Math.sin(c.yaw()) * distance, c.y(),
                c.z() + Math.cos(c.yaw()) * distance, c.yaw(), c.pitch()));
    }

    private void rotate(double angle) {
        setCamera(c -> new RoadPreview.Camera(c.x(), c.y(), c.z(), c.yaw() + angle, c.pitch()));
    }

    private void raise(double distance) {
        setCamera(c -> new RoadPreview.Camera(c.x(), c.y() + distance, c.z(), c.yaw(), c.pitch()));
    }

    private void tilt(double angle) {
        setCamera(c -> new RoadPreview.Camera(c.x(), c.y(), c.z(), c.yaw(),
                Math.max(-1.35, Math.min(1.35, c.pitch() + angle))));
    }

    private void overview() {
        setCamera(ignored -> {
            var c = scene.start();
            double yaw = c.yaw() + Math.PI / 4;
            return new RoadPreview.Camera(c.x() - Math.sin(yaw) * 18, c.y() + 21,
                    c.z() - Math.cos(yaw) * 18, yaw, -0.78);
        });
    }

    private void setCamera(UnaryOperator<RoadPreview.Camera> move) {
        RoadPreview.Camera next = move.apply(camera);
        camera = new RoadPreview.Camera(clamp(next.x(), scene.x(), scene.width()),
                clamp(next.y(), scene.y(), scene.height()), clamp(next.z(), scene.z(), scene.depth()), next.yaw(), next.pitch());
        requestFrame();
    }

    private static double clamp(double value, int lower, int length) {
        return Math.max(lower + 0.25, Math.min(lower + length - 0.25, value));
    }

    private void cancelFrame() {
        if (worker != null) {
            worker.cancel(true);
        }
    }

    private void requestFrame() {
        cancelFrame();
        RoadPreview.Camera pose = camera;
        worker = new SwingWorker<>() {
            @Override protected BufferedImage doInBackground() {
                return render(scene, pose, this::isCancelled);
            }

            @Override protected void done() {
                if (worker != this || isCancelled()) {
                    return;
                }
                try {
                    image = get();
                    canvas.repaint();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    org.slf4j.LoggerFactory.getLogger(RoadInspection.class).error("Could not render road preview", e.getCause());
                }
            }
        };
        worker.execute();
    }

    static BufferedImage render(RoadPreview.Scene scene, RoadPreview.Camera pose, java.util.function.BooleanSupplier cancelled) {
        int width = 448, height = 268;
        BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        double sy = Math.sin(pose.yaw()), cy = Math.cos(pose.yaw());
        double pitch = Math.sin(pose.pitch()), forward = Math.cos(pose.pitch());
        for (int y = 0; y < height; y++) {
            if (cancelled.getAsBoolean()) {
                return frame;
            }
            double vertical = (height / 2.0 - y - 0.5) / width * 1.35;
            for (int x = 0; x < width; x++) {
                double lateral = (x + 0.5 - width / 2.0) / width * 1.35;
                double facing = forward - vertical * pitch;
                double dx = sy * facing + cy * lateral, dy = pitch + vertical * forward, dz = cy * facing - sy * lateral;
                pixels[y * width + x] = trace(scene, pose, dx, dy, dz);
            }
        }
        return frame;
    }

    private static int trace(RoadPreview.Scene scene, RoadPreview.Camera pose, double dx, double dy, double dz) {
        int x = (int) Math.floor(pose.x()), y = (int) Math.floor(pose.y()), z = (int) Math.floor(pose.z());
        int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        double tx = boundary(pose.x(), x, dx), ty = boundary(pose.y(), y, dy), tz = boundary(pose.z(), z, dz);
        double px = 1 / Math.abs(dx), py = 1 / Math.abs(dy), pz = 1 / Math.abs(dz);
        double distance = 0;
        int face = 1;
        while (distance < 70) {
            int index = scene.index(x, y, z);
            if (index < 0) {
                break;
            }
            int shape = scene.shapes()[index];
            if (shape != 0 && distance > 0.025) {
                double hit = distance;
                int hitFace = face;
                if (shape > 1) {
                    double localY = pose.y() + dy * distance - y;
                    boolean misses = shape == 2 ? localY > 0.50001 : localY < 0.49999;
                    if (misses) {
                        hit = (y + 0.5 - pose.y()) / dy;
                        hit = hit >= distance && hit <= Math.min(tx, Math.min(ty, tz)) ? hit : Double.NaN;
                        hitFace = 1;
                    }
                }
                if (Double.isFinite(hit)) {
                    double light = hitFace == 1 ? (dy < 0 ? 1.12 : 0.62) : hitFace == 0 ? 0.80 : 0.92;
                    double a = hitFace == 0 ? pose.y() + dy * hit : pose.x() + dx * hit;
                    double b = hitFace == 2 ? pose.y() + dy * hit : pose.z() + dz * hit;
                    double edge = Math.min(distanceToEdge(a), distanceToEdge(b));
                    if (edge < 0.035 && hit < 32) {
                        light *= 0.91;
                    } else {
                        light *= 0.98 + 0.014 * ((x * 19 ^ y * 31 ^ z * 17) & 3);
                    }
                    return shade(scene.colours()[index], light, Math.max(0, (hit - 20) / 85));
                }
            }
            if (tx <= ty && tx <= tz) {
                distance = tx;
                x += sx;
                tx += px;
                face = 0;
            } else if (ty <= tz) {
                distance = ty;
                y += sy;
                ty += py;
                face = 1;
            } else {
                distance = tz;
                z += sz;
                tz += pz;
                face = 2;
            }
        }
        return shade(0x74add7, 1, 0.7 - 0.45 * Math.max(0, Math.min(1, dy)));
    }

    private static double distanceToEdge(double coordinate) {
        return Math.abs(coordinate - Math.rint(coordinate));
    }

    private static double boundary(double coordinate, int block, double direction) {
        return direction == 0 ? Double.POSITIVE_INFINITY
                : ((direction > 0 ? block + 1.0 : block) - coordinate) / direction;
    }

    private static int shade(int rgb, double light, double fog) {
        int result = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int lit = (int) Math.min(255, ((rgb >> shift) & 255) * light);
            result |= (int) ((1 - fog) * lit + fog * ((SKY >> shift) & 255)) << shift;
        }
        return result;
    }

    private final JPanel canvas = new JPanel() {
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (image != null) {
                g.drawImage(image, 0, 0, getWidth(), getHeight(), null);
            }
        }
    };
    private final RoadPreview.Scene scene;
    private RoadPreview.Camera camera;
    private BufferedImage image;
    private SwingWorker<BufferedImage, Void> worker;
    private static final int SKY = 0xb8dbef;
}
