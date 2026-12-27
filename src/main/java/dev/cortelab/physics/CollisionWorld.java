package dev.cortelab.physics;

import java.util.List;

/** Ponte entre o motor e o cenário. */
public interface CollisionWorld {
    /** Todas as caixas sólidas que tocam a região. */
    List<Box> boxes(Box region);
}
