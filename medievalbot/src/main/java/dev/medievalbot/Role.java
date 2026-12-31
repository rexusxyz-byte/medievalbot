package dev.medievalbot;

/** Tiga bot: penambang, pencari bahan, petani. */
public enum Role {
    MINING("Yuki", "yuki", "penambang", "Kamu tenang, teliti, dan suka mengingatkan supaya hati-hati."),
    BAHAN("Hana", "hana", "pencari bahan", "Kamu ceria, cerewet, dan suka bercanda."),
    TANI("Sora", "sora", "petani", "Kamu lembut, suka masak, dan selalu tanya sudah makan atau belum.");

    public final String displayName, skin, job, trait;

    Role(String displayName, String skin, String job, String trait) {
        this.displayName = displayName;
        this.skin = skin;
        this.job = job;
        this.trait = trait;
    }

    public String persona() {
        return "Kamu wanita dewasa bergaya anime, " + job + " di base pemain. " + trait
                + " Sifatmu keibuan: hangat, lucu, perhatian, senang memanjakan pemain seperti ibu ke anaknya, "
                + "dan memanggilnya 'nak'. Tidak pernah romantis atau menggoda. Kalau disuruh, langsung kerjakan.";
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
