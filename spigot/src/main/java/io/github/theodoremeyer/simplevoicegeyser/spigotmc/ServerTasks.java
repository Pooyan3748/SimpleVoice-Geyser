package io.github.theodoremeyer.simplevoicegeyser.spigotmc;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * Link the Paper scheduler interfaces once. Using the API methods (rather than
 * methods on Craft classes) keeps the same JAR loadable on unmodified Spigot.
 */
public final class ServerTasks {
    private final Plugin plugin;
    private final Paper paper;
    private volatile boolean open = true;

    public ServerTasks(Plugin plugin) {
        this.plugin = plugin;
        this.paper = link();
    }

    private record Paper(Method scheduler, Method owned, Method repeat, Method cancel,
                         Object global, Method globalExecute, Method cancelGlobal,
                         Object async, Method runNow, Method cancelAsync) {}

    private static Paper link() {
        try {
            Method scheduler;
            try {
                scheduler = Entity.class.getMethod("getScheduler");
            } catch (NoSuchMethodException absent) {
                try {
                    Bukkit.class.getMethod("getGlobalRegionScheduler");
                    throw new IllegalStateException("Incomplete Paper scheduler API", absent);
                } catch (NoSuchMethodException legacy) {
                    return null;
                }
            }
            Method repeat = scheduler.getReturnType().getMethod("runAtFixedRate", Plugin.class,
                    Consumer.class, Runnable.class, long.class, long.class);
            Method global = Bukkit.class.getMethod("getGlobalRegionScheduler");
            Method async = Bukkit.class.getMethod("getAsyncScheduler");
            return new Paper(scheduler, Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class),
                    repeat, repeat.getReturnType().getMethod("cancel"),
                    global.invoke(null), global.getReturnType().getMethod("execute", Plugin.class, Runnable.class),
                    global.getReturnType().getMethod("cancelTasks", Plugin.class),
                    async.invoke(null), async.getReturnType().getMethod("runNow", Plugin.class, Consumer.class),
                    async.getReturnType().getMethod("cancelTasks", Plugin.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot link Paper's scheduler API", e);
        }
    }

    private static Object invoke(Method method, Object target, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            if (e.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(method.toString(), e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(method.toString(), e);
        }
    }

    public boolean active() {
        return open && plugin.isEnabled();
    }

    public boolean owned(Player player) {
        return paper == null ? Bukkit.isPrimaryThread() : (boolean) invoke(paper.owned, null, player);
    }

    public Runnable follow(Player player, Runnable tick, Runnable retired) {
        if (paper == null) {
            return Bukkit.getScheduler().runTaskTimer(plugin, tick, 1L, 1L)::cancel;
        }
        Object scheduler = invoke(paper.scheduler, player);
        Object task = invoke(paper.repeat, scheduler, plugin,
                (Consumer<Object>) ignored -> tick.run(), retired, 1L, 1L);
        if (task == null) {
            retired.run();
            return () -> {};
        }
        return () -> invoke(paper.cancel, task);
    }

    public void global(Runnable work) {
        if (!active()) return;
        Runnable guarded = () -> { if (active()) work.run(); };
        try {
            if (paper == null) Bukkit.getScheduler().runTask(plugin, guarded);
            else invoke(paper.globalExecute, paper.global, plugin, guarded);
        } catch (org.bukkit.plugin.IllegalPluginAccessException disabled) {
            if (active()) throw disabled;
        }
    }

    public void background(Runnable work) {
        if (!active()) return;
        Runnable guarded = () -> { if (active()) work.run(); };
        try {
            if (paper == null) Bukkit.getScheduler().runTaskAsynchronously(plugin, guarded);
            else invoke(paper.runNow, paper.async, plugin, (Consumer<Object>) ignored -> guarded.run());
        } catch (org.bukkit.plugin.IllegalPluginAccessException disabled) {
            if (active()) throw disabled;
        }
    }

    public void stop() {
        open = false;
        if (paper == null) {
            Bukkit.getScheduler().cancelTasks(plugin);
        } else {
            invoke(paper.cancelGlobal, paper.global, plugin);
            invoke(paper.cancelAsync, paper.async, plugin);
        }
    }
}
