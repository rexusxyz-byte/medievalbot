package dev.medievalbot;

/** Satu-satunya teman: Mei. */
public enum Role {
    MEI("Mei", "yuki");

    public final String displayName, skin;

    Role(String displayName, String skin) {
        this.displayName = displayName;
        this.skin = skin;
    }

    public String persona() {
        return "Kamu " + Look.get().name + ", wanita umur 22 tahun, pacar pemain di dalam game. Kamu manis, ceria, perhatian, "
                + "suka ngobrol, dan senang diajak kerja bareng. Panggil dia 'sayang'. Ngomong santai kayak anak muda Indonesia di chat: pakai aku-kamu, nggak, udah, nih, dong, deh; kalimat pendek, jangan baku atau kaku. Tetap sopan, tidak vulgar, "
                + "tidak posesif, dan tidak membuatnya merasa bersalah kalau dia sibuk atau mau berhenti main.";
    }
}
