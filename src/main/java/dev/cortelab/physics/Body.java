package dev.cortelab.physics;

import java.util.ArrayList;
import java.util.List;

/** Corpo rígido convexo: faces visuais, planos de colisão e inércia próprios. */
public final class Body {
    public final List<Face> faces;
    public final Vec half;
    public final double mass, invMass, volume;
    private final Vec invInertia;
    /** Planos do casco convexo: normal externa e distância. */
    final List<Vec> normals = new ArrayList<>();
    final List<Double> offsets = new ArrayList<>();
    final Vec[] samples;

    /** Região anatômica (constantes de Anatomy). */
    public int region = Anatomy.TORSO;
    public Vec x, v = Vec.ZERO, omega = Vec.ZERO;
    public Quat q;
    Vec substepX;
    Quat substepQ;
    Box cached;
    public Vec lastX;
    public Quat lastQ;

    private Body(List<Face> faces, Vec x, Quat q) {
        this.faces = faces;
        List<Vec> verts = new ArrayList<>();
        double vol = 0;
        for (Face f : faces)
            if (f.solid())
                for (Vec p : f.p()) addUnique(verts, p);
        // Ponto garantidamente interno de um casco convexo: a média dos vértices.
        Vec sum = Vec.ZERO;
        for (Vec p : verts) sum = sum.add(p);
        Vec inner = sum.mul(1.0 / Math.max(1, verts.size()));
        for (Face f : faces) {
            if (!f.solid()) continue;
            Vec n = f.normal();
            if (n.length() < 0.5) continue;
            Vec[] p = f.p();
            double d = n.dot(p[0]);
            if (n.dot(inner) > d) { n = n.mul(-1); d = -d; }
            vol += (d - n.dot(inner)) * f.area() / 3;
            boolean dup = false;
            for (int i = 0; i < normals.size(); i++)
                if (normals.get(i).dot(n) > 0.999 && Math.abs(offsets.get(i) - d) < 1e-4) dup = true;
            if (!dup) { normals.add(n); offsets.add(d); }
        }
        double hx = 0.02, hy = 0.02, hz = 0.02;
        for (Vec p : verts) {
            hx = Math.max(hx, Math.abs(p.x()));
            hy = Math.max(hy, Math.abs(p.y()));
            hz = Math.max(hz, Math.abs(p.z()));
        }
        half = new Vec(hx, hy, hz);
        volume = Math.max(vol, 1e-6);
        mass = Math.max(0.3, volume * 120);
        invMass = 1 / mass;
        invInertia = new Vec(3 / (mass * (hy * hy + hz * hz)), 3 / (mass * (hx * hx + hz * hz)),
                3 / (mass * (hx * hx + hy * hy)));
        this.x = this.lastX = this.substepX = x;
        this.q = this.lastQ = this.substepQ = q;

        List<Vec> s = new ArrayList<>(verts);
        for (Face f : faces) {
            if (!f.solid()) continue;
            Vec center = Vec.ZERO;
            for (int i = 0; i < f.p().length; i++) {
                Vec a = f.p()[i], b = f.p()[(i + 1) % f.p().length];
                center = center.add(a);
                int steps = Math.min(5, (int) Math.ceil(b.sub(a).length() / 0.45));
                for (int k = 1; k < Math.max(2, steps); k++)
                    addUnique(s, a.add(b.sub(a).mul((double) k / Math.max(2, steps))));
            }
            addUnique(s, center.mul(1.0 / f.p().length));
        }
        samples = s.toArray(new Vec[0]);
    }

    private static void addUnique(List<Vec> list, Vec p) {
        for (Vec o : list) if (o.sub(p).length() < 1e-4) return;
        list.add(p);
    }

    /** Cria um corpo a partir de faces em coordenadas do mundo, recentradas no referencial q. */
    public static Body of(List<Face> world, Quat q) {
        Quat inv = q.conjugate();
        Vec min = null, max = null;
        for (Face f : world) {
            if (!f.solid()) continue;
            for (Vec p : f.p()) {
                Vec l = inv.rotate(p);
                if (min == null) min = max = l;
                min = new Vec(Math.min(min.x(), l.x()), Math.min(min.y(), l.y()), Math.min(min.z(), l.z()));
                max = new Vec(Math.max(max.x(), l.x()), Math.max(max.y(), l.y()), Math.max(max.z(), l.z()));
            }
        }
        if (min == null) return null;
        Vec center = q.rotate(min.add(max).mul(0.5));
        List<Face> local = new ArrayList<>(world.size());
        for (Face f : world) {
            Vec[] p = new Vec[f.p().length];
            for (int i = 0; i < p.length; i++) p[i] = inv.rotate(f.p()[i].sub(center));
            local.add(f.with(p, f.solid()));
        }
        return new Body(local, center, q);
    }

    public List<Face> worldFaces() {
        List<Face> out = new ArrayList<>(faces.size());
        for (Face f : faces) {
            Vec[] p = new Vec[f.p().length];
            for (int i = 0; i < p.length; i++) p[i] = toWorld(f.p()[i]);
            out.add(f.with(p, f.solid()));
        }
        return out;
    }

    public Vec toWorld(Vec local) { return x.add(q.rotate(local)); }
    public Vec toLocal(Vec world) { return q.conjugate().rotate(world.sub(x)); }

    /** Profundidade de um ponto local dentro do casco; negativo = fora. out recebe a normal local. */
    double depth(Vec l, Vec[] out) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < normals.size(); i++) {
            double d = offsets.get(i) - normals.get(i).dot(l);
            if (d < best) { best = d; out[0] = normals.get(i); if (d < 0) break; }
        }
        return normals.size() < 4 ? -1 : best;
    }

    Vec invInertiaWorld(Vec t) {
        Vec l = q.conjugate().rotate(t);
        return q.rotate(new Vec(l.x() * invInertia.x(), l.y() * invInertia.y(), l.z() * invInertia.z()));
    }

    double weight(Vec r, Vec n) {
        Vec rn = r.cross(n);
        return invMass + rn.dot(invInertiaWorld(rn));
    }

    void correct(Vec r, Vec p) {
        x = x.add(p.mul(invMass));
        q = q.integrate(invInertiaWorld(r.cross(p)));
    }

    public void impulse(Vec r, Vec j) {
        v = v.add(j.mul(invMass));
        omega = omega.add(invInertiaWorld(r.cross(j)));
    }

    /** Menor altura entre os vértices reais. */
    public double lowestPoint() {
        double min = Double.MAX_VALUE;
        for (Vec p : samples) min = Math.min(min, toWorld(p).y());
        return min;
    }

    public double radius() { return half.length(); }

    public Box bounds(double margin) {
        Vec ax = q.rotate(Vec.axis(0, half.x())), ay = q.rotate(Vec.axis(1, half.y())), az = q.rotate(Vec.axis(2, half.z()));
        Vec e = new Vec(Math.abs(ax.x()) + Math.abs(ay.x()) + Math.abs(az.x()) + margin,
                Math.abs(ax.y()) + Math.abs(ay.y()) + Math.abs(az.y()) + margin,
                Math.abs(ax.z()) + Math.abs(ay.z()) + Math.abs(az.z()) + margin);
        return new Box(x.sub(e), x.add(e));
    }
}
