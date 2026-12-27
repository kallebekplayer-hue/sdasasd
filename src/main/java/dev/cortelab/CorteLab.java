package dev.cortelab;

import net.minecraftforge.fml.common.Mod;

@Mod(CorteLab.ID)
public final class CorteLab {
    public static final String ID = "cortelab";

    public CorteLab() {
        Network.init();
    }
}
