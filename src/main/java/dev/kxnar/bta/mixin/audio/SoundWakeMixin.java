package dev.kxnar.bta.mixin.audio;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import paulscode.sound.CommandObject;
import paulscode.sound.CommandThread;
import paulscode.sound.Library;
import paulscode.sound.SoundSystem;
import paulscode.sound.SoundSystemConfig;
import paulscode.sound.StreamThread;

/**
 * Replaces Paulscode's fixed-duration polling sleeps during OpenAL init (200ms + 400ms)
 * and shutdown (100ms + 100ms) with condition notification and bounded Thread.join while
 * keeping stock THREAD_SYNC synchronization, command ordering and cleanup untouched.
 */
abstract class SoundWakeMixin {
    @Mixin(value = SoundSystem.class, remap = false)
    abstract static class System {
        @Shadow
        protected CommandThread commandThread;

        @Unique
        private static final Object opt$initSync = new Object();

        @Unique
        private static volatile boolean opt$initDone;

        @Inject(method = "initialized(ZZ)Z", at = @At("RETURN"), allow = 1)
        private static void opt$onInitialized(boolean action, boolean value, CallbackInfoReturnable<Boolean> cir) {
            if (action) {
                opt$initDone = value;
                if (value) {
                    synchronized (opt$initSync) {
                        opt$initSync.notifyAll();
                    }
                }
            }
        }

        // CommandThread.start() transitions the thread to RUNNABLE before returning;
        // newLibrary() immediately enqueues INITIALIZE and sets the sticky interrupt flag.
        @Redirect(
                method = "init(Ljava/lang/Class;)V",
                at = @At(value = "INVOKE", target = "Lpaulscode/sound/SoundSystem;snooze(J)V"),
                allow = 1)
        private void opt$skipStartupSnooze(long millis) {}

        @Redirect(
                method = "newLibrary(Ljava/lang/Class;)Z",
                at = @At(value = "INVOKE", target = "Lpaulscode/sound/SoundSystem;snooze(J)V"),
                allow = 1)
        private void opt$waitInitialized(long millis) {
            if (opt$initDone) return;
            synchronized (opt$initSync) {
                if (!opt$initDone) {
                    try {
                        opt$initSync.wait(millis);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        }

        @Redirect(
                method = "cleanup()V",
                at = @At(value = "INVOKE", target = "Lpaulscode/sound/SoundSystem;snooze(J)V"),
                allow = 1)
        private void opt$joinCommandThread(long millis) {
            CommandThread t = this.commandThread;
            if (t != null) {
                try {
                    t.join(millis);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    @Mixin(value = Library.class, remap = false)
    abstract static class Lib {
        @Shadow
        protected StreamThread streamThread;

        @Redirect(method = "cleanup()V", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V"), allow = 1)
        private void opt$joinStreamThread(long millis) throws InterruptedException {
            StreamThread t = this.streamThread;
            if (t != null) t.join(millis);
        }
    }

    // The command thread holds one lock for as long as it works off its queue, which includes
    // decoding a sound. Whoever wanted to add to the queue, the listener in every frame, had to
    // wait for that. Now they leave their command in front of it, in the same order.
    @Mixin(value = SoundSystem.class, remap = false)
    abstract static class Inbox {
        @Shadow
        protected List<CommandObject> commandQueue;

        @Unique
        private static final boolean opt$AUDIT = Boolean.getBoolean("btaopt.audit");

        @Unique
        private int opt$moved;

        @Unique
        private final Queue<CommandObject> opt$inbox = new ConcurrentLinkedQueue<>();

        @Inject(method = "CommandQueue", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$queue(CommandObject command, CallbackInfoReturnable<Boolean> cir) {
            if (commandQueue == null) return;
            if (command != null) {
                opt$inbox.add(command);
                cir.setReturnValue(true);
                return;
            }
            synchronized (SoundSystemConfig.THREAD_SYNC) {
                if (commandQueue != null)
                    for (CommandObject next; (next = opt$inbox.poll()) != null; ) {
                        commandQueue.add(next);
                        if (opt$AUDIT && ++opt$moved == 1024) java.lang.System.out.println("AUDIT sound commands=1024");
                    }
            }
        }
    }

    // The listener queues two commands per frame. An interrupt still wakes
    // the queue immediately, but need not allocate an exception and backtrace.
    @Mixin(value = CommandThread.class, remap = false)
    abstract static class Commands {
        @Redirect(
                method = "run",
                at = @At(value = "INVOKE", target = "Lpaulscode/sound/CommandThread;snooze(J)V"),
                require = 2,
                allow = 2)
        private void opt$park(CommandThread thread, long millis) {
            long left = TimeUnit.MILLISECONDS.toNanos(millis);
            long deadline = java.lang.System.nanoTime() + left;
            while (!Thread.interrupted() && left > 0) {
                LockSupport.parkNanos(thread, left);
                left = deadline - java.lang.System.nanoTime();
            }
        }
    }
}
