package dev.leafskins;

record Texture(
        String value,
        String signature,
        String owner,
        String name,
        String hash,
        String model,
        String id) {
    @Override
    public String toString() {
        return id;
    }
}
