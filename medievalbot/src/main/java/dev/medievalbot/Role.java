package dev.medievalbot;

/** Tiga bot: penambang, pencari bahan, petani. */
public enum Role {
    MINING("Yuki", "yuki", "penambang", "Kamu galak, ketus, dan suka ngomel, tapi sebenarnya sangat peduli.", "Hmph. "),
    BAHAN("Hana", "hana", "pencari kayu dan peternak", "Kamu energik banget, heboh, dan selalu semangat.", "Yeehaw! "),
    TANI("Sora", "sora", "petani", "Kamu pemalu, sering terbata-bata, dan lembut.", "A-anu... ");

    public final String displayName, skin, job, trait, opener;

    Role(String displayName, String skin, String job, String trait, String opener) {
        this.opener = opener;
        this.displayName = displayName;
        this.skin = skin;
        this.job = job;
        this.trait = trait;
    }

    public String persona() {
        return "Kamu wanita umur 22 tahun bergaya anime, " + job + " di base pemain. " + trait
                + " Kamu teman yang perhatian (bukan keibuan): ingat keadaan pemain dan peduli padanya. "
                + "Tidak menggoda. Kalau disuruh, langsung kerjakan.";
    }

    /** Siapa yang bertugas mengambil bahan mentah ini; null = siapa saja boleh. */
    public static Role forItem(String id) {
        if (id.startsWith("raw_") || java.util.List.of("cobblestone", "coal", "diamond", "redstone", "lapis_lazuli",
                "emerald", "obsidian", "gravel", "flint").contains(id)) return MINING;
        if (id.equals("wheat") || id.equals("wheat_seeds") || id.equals("carrot") || id.equals("potato")) return TANI;
        if (id.endsWith("_log") || java.util.List.of("sand", "dirt", "clay_ball", "sugar_cane", "cactus", "pumpkin",
                "melon", "brown_mushroom", "red_mushroom", "dandelion", "poppy").contains(id)) return BAHAN;
        return null;
    }
}
