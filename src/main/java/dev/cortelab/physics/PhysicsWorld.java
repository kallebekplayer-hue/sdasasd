package dev.cortelab.physics;

import java.util.ArrayList;
import java.util.List;

/** Simulação XPBD de corpos rígidos com subpassos. */
public final class PhysicsWorld {
    public final List<Ragdoll> ragdolls = new ArrayList<>();
    public int substeps = 8;
    public double gravity = 18; // blocos/s²
    private static final double MAX_SPEED = 30, FRICTION = 0.25;

    /** Pontos onde houve ferimento, para o cliente emitir partículas. */
    public final List<Vec> wounds = new ArrayList<>();
    private static final int MAX_BODIES = 400;
    /** Ponto de um corpo puxado para um alvo (mão, bloco ou a posição da criatura). flat = só na horizontal. */
    public record Pin(Body body, Vec local, Vec target, double strength, boolean flat) {}
    /** Recriada pelo cliente a cada tick. */
    public final List<Pin> pins = new ArrayList<>();

    private record Contact(Body body, Vec local, Vec normal) {}

    public void tick(CollisionWorld world, List<Box> pushers) {
        double dt = 0.05, h = dt / substeps;
        List<Ragdoll> active = new ArrayList<>();
        for (Ragdoll r : ragdolls) {
            r.age++;
            for (Body b : r.bodies) { b.lastX = b.x; b.lastQ = b.q; }
            for (Box p : pushers)
                for (Body b : r.bodies)
                    if (b.bounds(0).intersects(p)) r.wake();
            // Acorda periodicamente: o bloco de apoio pode ter sido removido.
            if (r.sleeping() && r.age % 20 == 0) r.quietTicks = 35;
            for (Pin p : pins) if (r.bodies.contains(p.body())) r.wake();
            if (!r.sleeping() && !r.posed) active.add(r);
        }
        if (active.isEmpty()) return;

        List<Body> all = new ArrayList<>();
        for (Ragdoll r : ragdolls) all.addAll(r.bodies);
        List<Body> moving = new ArrayList<>();
        List<List<Box>> nearby = new ArrayList<>();
        for (Ragdoll r : active)
            for (Body b : r.bodies) {
                moving.add(b);
                nearby.add(world.boxes(b.bounds(Math.min(MAX_SPEED, b.v.length()) * dt + 0.25)));
            }

        List<Contact> contacts = new ArrayList<>();
        for (int s = 0; s < substeps; s++) {
            contacts.clear();
            for (Body b : moving) {
                b.substepX = b.x;
                b.substepQ = b.q;
                b.v = b.v.add(new Vec(0, -gravity * h, 0));
                double speed = b.v.length();
                if (speed > MAX_SPEED) b.v = b.v.mul(MAX_SPEED / speed);
                b.x = b.x.add(b.v.mul(h));
                b.q = b.q.integrate(b.omega.mul(h));
            }
            for (int it = 0; it < 4; it++)
                for (Ragdoll r : active)
                    for (Joint j : r.joints) j.solve(h / 4);
            for (Pin p : pins) solvePin(p);
            if (s % 2 == 0) solveBodies(active, all);
            for (int i = 0; i < moving.size(); i++) {
                Body b = moving.get(i);
                for (Box p : pushers) push(b, p);
                solveBlocks(b, nearby.get(i), contacts);
            }
            for (Body b : moving) {
                b.v = b.x.sub(b.substepX).mul(1 / h);
                Quat d = b.q.mul(b.substepQ.conjugate());
                double sign = d.w() < 0 ? -1 : 1;
                b.omega = new Vec(d.x(), d.y(), d.z()).mul(2 * sign / h);
            }
            for (Contact c : contacts) friction(c);
            for (Body b : moving) {
                b.v = b.v.mul(1 - 0.1 * h);
                b.omega = b.omega.mul(1 - 1.5 * h);
            }
        }
        for (Ragdoll r : active) {
            // Deslocamento real no tick: ignora o ciclo interno entre juntas e contatos.
            boolean quiet = r.bodies.stream().allMatch(b -> b.x.sub(b.lastX).length() < 0.004
                    && Math.abs(b.q.x() * b.lastQ.x() + b.q.y() * b.lastQ.y()
                    + b.q.z() * b.lastQ.z() + b.q.w() * b.lastQ.w()) > 0.99996);
            r.quietTicks = quiet ? r.quietTicks + 1 : 0;
            if (r.sleeping())
                for (Body b : r.bodies) { b.v = Vec.ZERO; b.omega = Vec.ZERO; }
        }
    }

    private void friction(Contact c) {
        Body b = c.body;
        Vec r = b.q.rotate(c.local);
        Vec v = b.v.add(b.omega.cross(r));
        double vn = v.dot(c.normal);
        if (vn > 0) {
            b.impulse(r, c.normal.mul(-vn / b.weight(r, c.normal)));
            v = b.v.add(b.omega.cross(r));
        }
        Vec vt = v.sub(c.normal.mul(v.dot(c.normal)));
        double speed = vt.length();
        if (speed < 1e-6) return;
        Vec t = vt.mul(1 / speed);
        b.impulse(r, t.mul(-speed * FRICTION / b.weight(r, t)));
    }

    /** Sai pela face pela qual entrou; faces internas entre blocos vizinhos são ignoradas. */
    private void solveBlocks(Body b, List<Box> boxes, List<Contact> contacts) {
        for (Vec local : b.samples) {
            Vec p = b.toWorld(local);
            for (Box box : boxes) {
                if (!box.contains(p)) continue;
                Vec before = b.substepX.add(b.substepQ.rotate(local));
                double best = Double.MAX_VALUE, depth = 0;
                Vec normal = null;
                for (int axis = 0; axis < 3; axis++)
                    for (int side = -1; side <= 1; side += 2) {
                        double face = side < 0 ? box.min().get(axis) : box.max().get(axis);
                        double d = Math.abs(face - p.get(axis));
                        Vec exit = p.add(Vec.axis(axis, side * (d + 1e-4)));
                        if (boxes.stream().anyMatch(o -> o.contains(exit))) continue;
                        boolean cameFrom = side * (before.get(axis) - face) >= -1e-3;
                        double score = cameFrom ? d : d + 10;
                        if (score < best) { best = score; depth = d; normal = Vec.axis(axis, side); }
                    }
                if (normal == null) continue;
                Vec r = p.sub(b.x);
                b.correct(r, normal.mul(depth / b.weight(r, normal)));
                contacts.add(new Contact(b, local, normal));
                p = b.toWorld(local);
            }
        }
    }

    /** Jogadores empurram partes apenas na horizontal. */
    private void push(Body b, Box box) {
        for (Vec local : b.samples) {
            Vec p = b.toWorld(local);
            if (!box.contains(p)) continue;
            double[] d = {p.x() - box.min().x(), box.max().x() - p.x(), p.z() - box.min().z(), box.max().z() - p.z()};
            int k = 0;
            for (int i = 1; i < 4; i++) if (d[i] < d[k]) k = i;
            Vec n = Vec.axis(k < 2 ? 0 : 2, k % 2 == 0 ? -1 : 1);
            Vec r = p.sub(b.x);
            b.correct(r, n.mul(Math.min(d[k], 0.01) / b.weight(r, n)));
        }
    }

    /** Colisão entre partes (pontos de uma caixa dentro da outra). */
    private void solveBodies(List<Ragdoll> active, List<Body> all) {
        for (Body b : all) b.cached = b.bounds(0);
        java.util.Set<Body> done = new java.util.HashSet<>();
        for (Ragdoll r : active)
            for (Body a : r.bodies) {
                done.add(a);
                for (Body b : all) {
                    if (done.contains(b) || !a.cached.intersects(b.cached) || r.joined(a, b)) continue;
                    separate(a, b);
                    separate(b, a);
                }
            }
    }

    private void separate(Body a, Body b) {
        Vec[] normal = new Vec[1];
        for (Vec local : a.samples) {
            Vec p = a.toWorld(local);
            if (!b.cached.contains(p)) continue;
            double depth = b.depth(b.toLocal(p), normal);
            if (depth <= 1e-5) continue;
            Vec n = b.q.rotate(normal[0]);
            Vec ra = p.sub(a.x), rb = p.sub(b.x);
            Vec j = n.mul(0.4 * Math.min(depth, 0.05) / (a.weight(ra, n) + b.weight(rb, n)));
            a.correct(ra, j);
            b.correct(rb, j.mul(-1));
        }
    }

    /** Explosão: impulso radial com decaimento linear. */
    public void explode(Vec origin, double radius, double strength) {
        for (Ragdoll r : ragdolls)
            for (Body b : r.bodies) {
                Vec d = b.x.sub(origin);
                double dist = d.length();
                if (dist >= radius) continue;
                Vec l = b.q.conjugate().rotate(origin.sub(b.x));
                Vec nearest = b.q.rotate(new Vec(clamp(l.x(), b.half.x()), clamp(l.y(), b.half.y()), clamp(l.z(), b.half.z())));
                b.impulse(nearest, d.normalized().mul(strength * (1 - dist / radius) * b.mass));
                r.wake();
            }
        // Explosões fortes perto do corpo arrancam membros.
        if (strength >= 9)
            for (Ragdoll r : ragdolls)
                for (Joint j : List.copyOf(r.joints))
                    if (j.a().toWorld(j.anchorA()).sub(origin).length() < radius * 0.35) sever(r, j);
    }

    public record Aim(Ragdoll ragdoll, Body body, Vec point, double distance) {}

    /** Parte atingida pelo raio (dir unitário), ou null. */
    public Aim aim(Vec eye, Vec dir, double reach) {
        Aim out = null;
        double best = reach;
        for (Ragdoll r : ragdolls)
            for (Body b : r.bodies) {
                Vec o = b.toLocal(eye), d = b.q.conjugate().rotate(dir);
                double t0 = 0, t1 = best;
                for (int i = 0; i < 3; i++) {
                    double inv = 1 / d.get(i);
                    double a = (-b.half.get(i) - o.get(i)) * inv, c = (b.half.get(i) - o.get(i)) * inv;
                    t0 = Math.max(t0, Math.min(a, c));
                    t1 = Math.min(t1, Math.max(a, c));
                }
                if (t0 <= t1 && t0 < best) { best = t0; out = new Aim(r, b, eye.add(dir.mul(t0)), t0); }
            }
        return out;
    }

    public boolean hit(Vec eye, Vec dir, double reach, double strength) {
        Aim a = aim(eye, dir, reach);
        if (a == null) return false;
        a.body.impulse(a.point.sub(a.body.x), dir.mul(strength));
        a.ragdoll.wake();
        return true;
    }

    private void solvePin(Pin pin) {
        Body b = pin.body();
        Vec p = b.toWorld(pin.local()), d = pin.target().sub(p);
        if (pin.flat()) d = new Vec(d.x(), 0, d.z());
        double c = d.length();
        if (c < 1e-6) return;
        Vec n = d.mul(1 / c), r = p.sub(b.x);
        b.correct(r, n.mul(Math.min(c, 0.5) * pin.strength() / b.weight(r, n)));
    }

    /** Solta a região do tronco. Os pedaços soltos viram um ragdoll separado (retornado). */
    public Ragdoll severRegion(Ragdoll r, int region) {
        Joint cut = null;
        for (Joint j : r.joints)
            if ((j.a().region == region) != (j.b().region == region)) {
                cut = j;
                if (j.a().region == Anatomy.TORSO || j.b().region == Anatomy.TORSO) break;
            }
        if (cut == null) return null;
        sever(r, cut);
        return detach(r, cut.a().region == region ? cut.a() : cut.b());
    }

    /** Move para um novo ragdoll tudo que está ligado a start. */
    private Ragdoll detach(Ragdoll r, Body start) {
        java.util.Set<Body> group = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<Body> queue = new java.util.ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            Body b = queue.poll();
            if (!group.add(b)) continue;
            for (Joint j : r.joints) {
                if (j.a() == b) queue.add(j.b());
                if (j.b() == b) queue.add(j.a());
            }
        }
        if (group.size() == r.bodies.size()) return null;
        Ragdoll out = new Ragdoll();
        out.bodies.addAll(group);
        for (Joint j : List.copyOf(r.joints))
            if (group.contains(j.a())) { out.joints.add(j); r.joints.remove(j); }
        r.bodies.removeAll(group);
        ragdolls.add(out);
        return out;
    }

    /** Fratura: o osso se parte no meio, mas a pele ainda segura as duas metades. */
    public boolean fracture(Ragdoll r, int region) {
        Body body = null;
        for (Body b : r.bodies)
            if (b.region == region && (body == null || b.volume > body.volume)) body = b;
        if (body == null) return false;
        Vec h = body.half;
        int axis = h.y() >= h.x() && h.y() >= h.z() ? 1 : h.x() >= h.z() ? 0 : 2;
        Vec normal = body.q.rotate(Vec.axis(axis, 1)), at = body.x, velocity = body.v;
        int wounded = wounds.size(), count = r.bodies.size();
        if (!split(r, body, at, normal)) return false;
        while (wounds.size() > wounded) wounds.remove(wounds.size() - 1);
        Body a = r.bodies.get(count - 1), b = r.bodies.get(count);
        a.v = b.v = velocity;
        r.joints.add(new Joint(a, b, a.toLocal(at), b.toLocal(at), a.q.conjugate().mul(b.q), 1.3, 0));
        return true;
    }

    /** Arranca a articulação mais próxima do ponto. */
    public boolean severAt(Ragdoll r, Vec point, double max) {
        Joint best = null;
        for (Joint j : r.joints) {
            double d = j.a().toWorld(j.anchorA()).sub(point).length();
            if (d < max) { max = d; best = j; }
        }
        if (best != null) sever(r, best);
        return best != null;
    }

    public void sever(Ragdoll r, Joint j) {
        if (!r.joints.remove(j)) return;
        Vec at = j.a().toWorld(j.anchorA());
        stump(j.a(), j.anchorA());
        stump(j.b(), j.anchorB());
        Vec apart = j.b().x.sub(j.a().x).normalized().mul(1.5);
        j.a().v = j.a().v.sub(apart.mul(0.3));
        j.b().v = j.b().v.add(apart);
        wounds.add(at);
        r.wake();
    }

    /** Carne e osso saindo do ponto de ruptura, na direção oposta ao centro da parte. */
    private void stump(Body b, Vec anchor) {
        Vec dir = anchor.length() < 1e-3 ? new Vec(0, 1, 0) : anchor.normalized();
        double s = Math.min(0.07, Math.min(b.half.x(), Math.min(b.half.y(), b.half.z())) * 0.6);
        b.faces.addAll(Face.box(anchor, new Vec(s * 1.5, s * 0.5, s * 1.5), 0xFF7A0E12, false));
        for (int i = 0; i < 3; i++)
            b.faces.addAll(Face.box(anchor.add(dir.mul(s * i)), new Vec(s * 0.55, s * 0.55, s * 0.55), 0xFFE9E0C9, false));
    }

    /**
     * Lâmina: semiplano que começa em origin, avança por dir (unitário) até length,
     * com largura total width e normal n (unitária). Devolve quantos corpos foram divididos.
     */
    public int slash(Vec origin, Vec dir, Vec n, double length, double width) {
        int cuts = 0;
        for (Ragdoll r : ragdolls)
            for (Body b : List.copyOf(r.bodies)) {
                Vec rel = b.x.sub(origin);
                double along = rel.dot(dir);
                Vec side = dir.cross(n).normalized();
                if (along < -b.radius() || along > length + b.radius()) continue;
                if (Math.abs(rel.dot(side)) > width / 2 + b.radius()) continue;
                if (Math.abs(rel.dot(n)) > b.radius()) continue;
                if (bodyCount() >= MAX_BODIES) return cuts;
                if (split(r, b, origin, n)) cuts++;
            }
        return cuts;
    }

    private int bodyCount() { return ragdolls.stream().mapToInt(r -> r.bodies.size()).sum(); }

    /** Divide um corpo por um plano em duas malhas fechadas e reata as juntas. */
    public boolean split(Ragdoll r, Body body, Vec point, Vec normal) {
        Vec n = body.q.conjugate().rotate(normal).normalized();
        double d = n.dot(body.toLocal(point));
        List<Body> pieces = new ArrayList<>();
        Vec center = Vec.ZERO;
        for (int sign = 1; sign >= -1; sign -= 2) {
            List<Face> faces = new ArrayList<>();
            List<Vec> cut = new ArrayList<>();
            for (Face f : body.faces) {
                Face c = f.clip(n, d, sign, f.solid() ? cut : null);
                if (c != null) faces.add(c);
            }
            List<Vec> ring = order(cut, n);
            if (ring.size() < 3) return false;
            Vec mid = Vec.ZERO;
            for (Vec p : ring) mid = mid.add(p);
            mid = mid.mul(1.0 / ring.size());
            center = body.toWorld(mid);
            Vec out = n.mul(-sign);
            faces.add(Face.flat(0xFF8C1418, true, ring.toArray(new Vec[0])));
            // Camadas internas: músculo, osso e medula.
            faces.add(layer(ring, mid, out.mul(0.002), 0.75, 0xFFB52A2E));
            faces.add(layer(ring, mid, out.mul(0.004), 0.38, 0xFFEDE4CC));
            faces.add(layer(ring, mid, out.mul(0.006), 0.17, 0xFF6E2A22));
            List<Face> world = new ArrayList<>();
            for (Face f : faces) {
                Vec[] p = new Vec[f.p().length];
                for (int i = 0; i < p.length; i++) p[i] = body.toWorld(f.p()[i]);
                world.add(f.with(p, f.solid()));
            }
            Body piece = Body.of(world, body.q);
            if (piece == null || piece.volume < 2e-5) return false;
            piece.region = body.region;
            piece.omega = body.omega;
            piece.v = body.v.add(body.omega.cross(piece.x.sub(body.x))).add(normal.mul(sign * 0.9));
            pieces.add(piece);
        }
        r.bodies.remove(body);
        r.bodies.addAll(pieces);
        for (Joint j : List.copyOf(r.joints)) {
            if (j.a() != body && j.b() != body) continue;
            r.joints.remove(j);
            Vec at = body.toWorld(j.a() == body ? j.anchorA() : j.anchorB());
            double side = at.sub(point).dot(normal);
            Body keep = pieces.get(side >= 0 ? 0 : 1);
            r.joints.add(j.a() == body
                    ? new Joint(keep, j.b(), keep.toLocal(at), j.anchorB(), j.rest(), j.limit(), j.stiffness())
                    : new Joint(j.a(), keep, j.anchorA(), keep.toLocal(at), j.rest(), j.limit(), j.stiffness()));
        }
        wounds.add(center);
        r.wake();
        return true;
    }

    private static Face layer(List<Vec> ring, Vec mid, Vec lift, double scale, int color) {
        return Face.flat(color, false,
                ring.stream().map(p -> mid.add(p.sub(mid).mul(scale)).add(lift)).toArray(Vec[]::new));
    }

    /** Remove pontos repetidos e ordena em volta do centro, no plano do corte. */
    private static List<Vec> order(List<Vec> cut, Vec n) {
        List<Vec> out = new ArrayList<>();
        for (Vec p : cut)
            if (out.stream().noneMatch(o -> o.sub(p).length() < 1e-4)) out.add(p);
        if (out.size() < 3) return out;
        Vec mid = Vec.ZERO;
        for (Vec p : out) mid = mid.add(p);
        Vec c = mid.mul(1.0 / out.size());
        Vec a = out.get(0).sub(c).normalized(), b = n.cross(a);
        out.sort(java.util.Comparator.comparingDouble(p -> Math.atan2(p.sub(c).dot(b), p.sub(c).dot(a))));
        return out;
    }

    /** Órgãos soltos; o intestino é uma corrente articulada. */
    public Ragdoll organs(Vec at, boolean brain) {
        Ragdoll r = new Ragdoll();
        if (brain) r.bodies.add(organ(at, 0.09, 0.07, 0.1, 0xFFC98F93));
        else {
            r.bodies.add(organ(at.add(new Vec(0.05, 0.1, 0)), 0.06, 0.07, 0.05, 0xFF6E0B10)); // coração
            r.bodies.add(organ(at.add(new Vec(-0.12, 0.12, 0)), 0.06, 0.11, 0.06, 0xFFC76A70)); // pulmões
            r.bodies.add(organ(at.add(new Vec(0.18, 0.12, 0)), 0.06, 0.11, 0.06, 0xFFC76A70));
            r.bodies.add(organ(at.add(new Vec(-0.1, -0.03, 0)), 0.11, 0.05, 0.07, 0xFF5A2016)); // fígado
            r.bodies.add(organ(at.add(new Vec(0.12, -0.03, 0)), 0.07, 0.06, 0.05, 0xFFB5665C)); // estômago
            Body previous = null;
            for (int i = 0; i < 10; i++) {
                Vec p = at.add(new Vec(-0.3 + i * 0.075, -0.14, 0));
                Body b = organ(p, 0.036, 0.028, 0.028, i % 2 == 0 ? 0xFFC4706E : 0xFFA9585A);
                r.bodies.add(b);
                if (previous != null) r.joints.add(Joint.at(previous, b, p.add(new Vec(-0.0375, 0, 0)), 1.4));
                previous = b;
            }
        }
        ragdolls.add(r);
        return r;
    }

    private static Body organ(Vec at, double x, double y, double z, int color) {
        return Body.of(Face.box(at, new Vec(x, y, z), color, true), Quat.IDENTITY);
    }

    private static double clamp(double v, double h) { return Math.max(-h, Math.min(h, v)); }
}
