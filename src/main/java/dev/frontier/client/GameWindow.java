package dev.frontier.client;

import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.function.LongSupplier;
import net.neoforged.fml.loading.FMLConfig;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;

/** Ask for the best supported context on the real game window, without an early renderer. */
public final class GameWindow {
    private GameWindow() {}

    public static long open(LongSupplier create) {
        // NoVizFallback preserves the window hints already set by Minecraft, Iris and Sodium.
        // Try only the version hints, leaving title, monitor, visibility and profile intact.
        List<String> skip = FMLConfig.getListConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_SKIP_GL_VERSIONS);
        GLFWErrorCallback error = GLFW.glfwSetErrorCallback(null);
        try {
            for (int version : new int[]{46,45,44,43,42,41,40,33}) {
                int major = version / 10, minor = version % 10;
                if (skip.contains(major + "." + minor)) continue;
                hints(major, minor);
                long window = create.getAsLong();
                if (window != 0) {
                    LogUtils.getLogger().info("Frontier game window created with OpenGL request {}.{}",major,minor);
                    return window;
                }
                int reason = GLFW.glfwGetError(null);
                // A machine may not provide a particular context version or profile.
                // Leave operational failures to the normal boot error handler.
                if (reason != GLFW.GLFW_VERSION_UNAVAILABLE && reason != GLFW.GLFW_PLATFORM_ERROR
                        && reason != GLFW.GLFW_FORMAT_UNAVAILABLE) break;
            }
        } finally {
            GLFW.glfwSetErrorCallback(error);
        }
        hints(3, 2);
        LogUtils.getLogger().warn("No higher OpenGL context available. Starting with Minecraft's 3.2 request");
        return create.getAsLong();
    }

    private static void hints(int major, int minor) {
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, major);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, minor);
    }
}

