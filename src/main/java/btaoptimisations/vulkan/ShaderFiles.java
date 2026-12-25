package btaoptimisations.vulkan;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Our own shaders. They lie in the resources, in the folder with the same name as this package. */
final class ShaderFiles {
    private ShaderFiles() {}

    private static final Pattern INCLUDE = Pattern.compile("(?m)^#include \"(.+)\"$");

    /** The text of a file, with others in the place of lines such as {@code #include "screen.glsl"}. */
    static String read(String name) {
        try (var in = ShaderFiles.class.getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("The mod jar has no " + name);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return INCLUDE.matcher(text).replaceAll(include -> Matcher.quoteReplacement(read(include.group(1))));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
