package com.catfish.battery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Original 1180×470 pack space, with the web view's left and right system gutters. */
public final class SchematicGeometry {
    public static final int LEFT = -100, WIDTH = 1390, HEIGHT = 470;

    public static final class Fit {
        private final float scale;
        private final float offsetX;
        private final float offsetY;
        private final float sideOutset;
        private final float verticalOutset;

        Fit(float scale, float offsetX, float offsetY, float sideOutset, float verticalOutset) {
            this.scale = scale;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.sideOutset = sideOutset;
            this.verticalOutset = verticalOutset;
        }

        public float scale() { return scale; }
        public float offsetX() { return offsetX; }
        public float offsetY() { return offsetY; }
        /** Extra design-space room on each side; the central 3D pack keeps its original aspect and anchors. */
        public float sideOutset() { return sideOutset; }
        /** Extra room above/below the unchanged central pack; peripheral cards fill the available height. */
        public float verticalOutset() { return verticalOutset; }

        public float x(float designX) { return offsetX + designX * scale; }
        public float y(float designY) { return offsetY + designY * scale; }
        public float designX(float x) { return (x - offsetX) / scale; }
        public float designY(float y) { return (y - offsetY) / scale; }
    }

    public static Fit fit(float width, float height) {
        float scale = Math.min(width / WIDTH, height / HEIGHT);
        return new Fit(scale, (width - WIDTH * scale) / 2 - LEFT * scale,
                (height - HEIGHT * scale) / 2, scale > 0 ? Math.max(0, (width / scale - WIDTH) / 2) : 0,
                scale > 0 ? Math.max(0, (height / scale - HEIGHT) / 2) : 0);
    }

    /**
     * Interleaved design-space x/y coordinates in forward flow order. Layout 2026-11-19: every wire is one straight run
     * from a port on the pack outline or a card edge into the next card's edge (Loads and 12 V share x 884).
     * hv: pack apex -> Loads card; dc: pack lower-right face -> DC-DC; lv: DC-DC -> 12 V; chg: inlet -> Loads card.
     */
    public static float[] flowPath(String key) {
        return switch (key) {
            case "hv" -> new float[]{764,192, 884,192};
            case "dc" -> new float[]{430,392, 574,392};
            case "lv" -> new float[]{856,392, 884,392};
            case "chg" -> new float[]{856,298, 884,298};
            default -> throw new IllegalArgumentException(key);
        };
    }

    static float[] flowPath(String key, float sideOutset) {
        return flowPath(key, sideOutset, 0);
    }

    static float[] flowPath(String key, float sideOutset, float verticalOutset) {
        float[] path = flowPath(key);
        if (!"dc".equals(key)) path[path.length - 2] += sideOutset;
        if ("dc".equals(key)) path[path.length - 1] += verticalOutset;
        if ("lv".equals(key)) {
            path[1] += verticalOutset;
            path[path.length - 1] += verticalOutset;
        }
        return path;
    }

    /** Spread the left-hand legend from its first group header to its last row; pack anchors stay fixed. */
    static float sensorRowY(float y, float verticalOutset) {
        return y + verticalOutset * (2 * (y - 178) / (440 - 178) - 1);
    }

    static final class Point {
        private final float x;
        private final float y;

        Point(float x, float y) {
            this.x = x;
            this.y = y;
        }

        float x() { return x; }
        float y() { return y; }
    }
    static final class Box {
        private final int cell;
        private final float depth;
        private final Face side;
        private final Face front;
        private final Face top;

        Box(int cell, float depth, Face side, Face front, Face top) {
            this.cell = cell;
            this.depth = depth;
            this.side = side;
            this.front = front;
            this.top = top;
        }

        int cell() { return cell; }
        float depth() { return depth; }
        Face side() { return side; }
        Face front() { return front; }
        Face top() { return top; }
    }
    static final class Face {
        private final Point a;
        private final Point b;
        private final Point c;
        private final Point d;

        Face(Point a, Point b, Point c, Point d) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
        }

        Point a() { return a; }
        Point b() { return b; }
        Point c() { return c; }
        Point d() { return d; }

        List<Point> points() { return List.of(a, b, c, d); }
        boolean contains(float x, float y) {
            boolean positive = false, negative = false;
            List<Point> points = points();
            for (int i = 0; i < 4; i++) {
                Point p = points.get(i), q = points.get((i + 1) % 4);
                float cross = (q.x - p.x) * (y - p.y) - (q.y - p.y) * (x - p.x);
                positive |= cross > 0;
                negative |= cross < 0;
            }
            return !(positive && negative);
        }
    }

    static Point iso(float x, float y, float z) {
        // 460: the pack sits 70 units left of the WebView original, so it does not crowd the right-hand cards
        return new Point(460 + (x + y - 270) * 1.1f,
                273.75f + (y - x + 90) * .62f - z * 1.25f);
    }

    static Box box(int cell, float x, float y, float z, float w, float h, float rise) {
        Point a = iso(x,y,z+rise), b = iso(x+w,y,z+rise);
        Point c = iso(x+w,y+h,z+rise), d = iso(x,y+h,z+rise);
        return new Box(cell, y+h/2-x-w/2+z/2,
                new Face(a,d,iso(x,y+h,z),iso(x,y,z)),
                new Face(d,c,iso(x+w,y+h,z),iso(x,y+h,z)), new Face(a,b,c,d));
    }

    static List<Box> solids() { return solids(118); }

    // Modules in plan (2026-12 redesign, EnergyFlow look): P1 back-left, P4 back-right, P2 front-left, P3 front-right.
    // Each is a casing (z 12..CASE_TOP) holding its cells as a grid of tiles (z TILE_Z..TILE_TOP); the sensor tags and
    // the bus bars stay on the tile tops at z 44, as on the original drawing.
    static final float[][] MODULE_AT = {{62,0},{62,94},{216,94},{216,0}}; // P1 P2 P3 P4
    static final float MODULE_W = 146, MODULE_H = 86, CASE_TOP = 39, TILE_Z = 39, TILE_TOP = 44, TILE_PAD = 5, TILE_GAP = 3;

    /** Grid rows for a module of n cells: tiles about as deep as they are wide (4 for 28-34 cells). */
    static int tileRows(int n) {
        return Math.max(1, Math.round((float) Math.sqrt(n * (MODULE_H - 2 * TILE_PAD) / (MODULE_W - 2 * TILE_PAD))));
    }

    /**
     * Each cell's tile in plan: {cell, module, x, y, w, h}. Rows run back to front and cells left to right in each row;
     * a module whose cells do not fill the grid gives the first rows one more cell, so every row spans the module.
     */
    static float[][] tiles(int cells) {
        int[] size = VehicleProfile.modules(cells), start = VehicleProfile.moduleStarts(cells);
        float[][] out = new float[cells][];
        for (int m = 0; m < 4; m++) {
            int n = size[m], rows = tileRows(n), cell = start[m];
            float pitchY = (MODULE_H - 2 * TILE_PAD + TILE_GAP) / rows;
            for (int r = 0; r < rows; r++) {
                int inRow = n / rows + (r < n % rows ? 1 : 0);
                if (inRow == 0) continue;
                float pitchX = (MODULE_W - 2 * TILE_PAD + TILE_GAP) / inRow;
                for (int k = 0; k < inRow; k++, cell++) {
                    out[cell - 1] = new float[]{cell, m, MODULE_AT[m][0] + TILE_PAD + k * pitchX,
                            MODULE_AT[m][1] + TILE_PAD + r * pitchY, pitchX - TILE_GAP, pitchY - TILE_GAP};
                }
            }
        }
        return out;
    }

    /**
     * The BMS block and one tile per cell. Cell ranges per module follow {@link VehicleProfile#modules(int)} (118 =
     * 30 30 29 29, 116 = 29 x 4, 134 = 34 34 33 33); positions are illustrative.
     */
    static List<Box> solids(int cells) {
        List<Box> boxes = new ArrayList<>();
        boxes.add(box(0,0,0,12,54,180,42));
        for (float[] t : tiles(cells)) boxes.add(box((int) t[0],t[2],t[3],TILE_Z,t[4],t[5],TILE_TOP-TILE_Z));
        boxes.sort(Comparator.comparingDouble(Box::depth));
        return List.copyOf(boxes);
    }

    static final class Sensor {
        private final int number;
        private final String label;
        private final String name;
        private final Point anchor;
        private final Point labelAt;
        private final int color;
        private final int outline;
        private final float lane;

        Sensor(int number, String label, String name, Point anchor, Point labelAt,
                  int color, int outline, float lane) {
            this.number = number;
            this.label = label;
            this.name = name;
            this.anchor = anchor;
            this.labelAt = labelAt;
            this.color = color;
            this.outline = outline;
            this.lane = lane;
        }

        int number() { return number; }
        String label() { return label; }
        String name() { return name; }
        Point anchor() { return anchor; }
        Point labelAt() { return labelAt; }
        int color() { return color; }
        int outline() { return outline; }
        float lane() { return lane; }

        boolean tag() { return Float.isNaN(lane); }
    }

    /**
     * Sensor legend under the HV pack figures (2026-11-19, lowered 2026-12-01): four groups, each header 22 above its
     * first row, rows 26 apart, 32 from a group's last row to the next header. Rows: dot at x -79, label from -67, value right-aligned at 42,
     * trace from 48 along the row's own lane. Port order on the BMS face, top first (owner): coolant out, coolant in,
     * DC+, DC−. Pack tags hang straight 38 units above (behind the bus: P1, P4) or below (P2, P3, air) their anchor.
     */
    static final String[] LEGEND_GROUPS = {"BMS SYSTEM", "HV BUS", "COOLANT", "DC CHARGE"};
    static final float[] LEGEND_HEADER_Y = {178, 232, 312, 392};
    static final float LEGEND_X = -84, LEGEND_VALUE_X = 42, LEGEND_TRACE_X = 48, TAG_DROP = 38;

    static List<Sensor> sensors() {
        return List.of(
                tag(1,"P1","P1",iso(135,43,44),-TAG_DROP),
                tag(4,"P4","P4",iso(289,43,44),-TAG_DROP),
                tag(2,"P2","P2",iso(135,137,44),TAG_DROP),
                tag(3,"P3","P3",iso(289,137,44),TAG_DROP),
                row(11,"board","BMS board",iso(27,20,54),200,200,0xff8f9cb3),
                row(7,"B+","B+",iso(70,87,45),254,186,0xfff2616b),
                row(8,"B−","B−",iso(54,92,45),280,172,0xff1a1e26),
                row(5,"out","Coolant out",iso(-1,66,27),334,158,0xfff0792a),
                row(6,"in","Coolant in",iso(-1,86,27),360,144,0xff2f8fe0),
                row(9,"DC+","DC+",iso(-1,126,27),414,150,0xfff2616b),
                row(10,"DC−","DC−",iso(-1,148,27),440,164,0xff1a1e26),
                tag(12,"air","Air",iso(208,90,30),TAG_DROP));
    }

    /** A legend row's circuit-board trace: right from the row, down or up its lane, right into the anchor. */
    static float[] legendTrace(Sensor s) {
        return legendTrace(s, 0);
    }

    static float[] legendTrace(Sensor s, float verticalOutset) {
        Point a = s.anchor();
        float y = sensorRowY(s.labelAt().y(), verticalOutset)-5;
        if (Math.abs(a.y-y) < 2) return new float[]{LEGEND_TRACE_X,y,a.x,a.y};
        return trace(new Point(LEGEND_TRACE_X,y),new Point(s.lane(),y),new Point(s.lane(),a.y),a);
    }

    private static Sensor row(int n, String label, String name, Point at, float y, float lane, int color) {
        return new Sensor(n,label,name,at,new Point(LEGEND_X,y),color,
                color == 0xff1a1e26 ? 0xff5a6478 : 0xff0a0f16,lane);
    }

    private static Sensor tag(int n, String label, String name, Point at, float dy) {
        return new Sensor(n,label,name,at,new Point(at.x,at.y+dy),0,0,Float.NaN);
    }

    static float[] trace(Point... points) {
        float[] result = new float[(points.length - 1) * 4];
        result[0] = points[0].x;
        result[1] = points[0].y;
        int next = 2;
        for (int i = 1; i < points.length - 1; i++) {
            Point p = points[i-1], q = points[i], r = points[i+1];
            float incoming = (float) Math.hypot(q.x-p.x,q.y-p.y);
            float outgoing = (float) Math.hypot(r.x-q.x,r.y-q.y);
            float corner = Math.min(5,Math.min(incoming,outgoing)/2);
            if (incoming < 1 || outgoing < 1) corner = 0;
            float before = incoming == 0 ? 0 : corner/incoming;
            float after = outgoing == 0 ? 0 : corner/outgoing;
            result[next++] = q.x-(q.x-p.x)*before;
            result[next++] = q.y-(q.y-p.y)*before;
            result[next++] = q.x+(r.x-q.x)*after;
            result[next++] = q.y+(r.y-q.y)*after;
        }
        Point end = points[points.length-1];
        result[next++] = end.x;
        result[next] = end.y;
        return result;
    }

    private SchematicGeometry() {}
}
