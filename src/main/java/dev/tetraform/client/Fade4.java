package dev.tetraform.client;

/** Added to every entity render state: how opaque to draw the entity (1 = normal, less = a creature off the slice). */
public interface Fade4 {
    float tetraform$alpha();

    void tetraform$setAlpha(float alpha);
}
