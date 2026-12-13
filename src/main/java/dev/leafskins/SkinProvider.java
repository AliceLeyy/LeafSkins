package dev.leafskins;

interface SkinProvider {
    /** Resolves a canonical username, UUID, or approved image to a verified signed property. */
    Texture fetch(Source source, Deadline deadline);
}
