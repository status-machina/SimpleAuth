package com.statusmachina.simpleauth;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.StringArgument;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack; // Mojang mapping
import net.minecraft.commands.Commands; // Mojang mapping
import net.minecraft.network.chat.Component; // Mojang mapping
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

public class ConsoleCommand {

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, SimpleAuth mod) {
        dispatcher.register(Commands.literal("setpassword")
            .then(Commands.argument("player", StringArgument.string())
                .then(Commands.argument("password", StringArgument.string())
                    .executes(context -> executeSetPassword(context, mod)))));

        dispatcher.register(Commands.literal("setrememberusers")
            .then(Commands.argument("duration", StringArgument.string())
                .executes(context -> executeSetRemember(context, mod))));

        dispatcher.register(Commands.literal("setauthtimeout")
            .then(Commands.argument("seconds", StringArgument.string())
                .executes(context -> executeSetAuthTimeout(context, mod))));

        dispatcher.register(Commands.literal("listusers")
            .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_OWNERS))
            .executes(consoleOnly(context -> executeListUsers(context, mod))));

        dispatcher.register(Commands.literal("removeuser")
            .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_OWNERS))
            .then(Commands.argument("player", StringArgument.word())
                .executes(consoleOnly(context -> executeRemoveUser(context, mod)))));
    }

    /**
     * Limits a command to the server console and RCON. The owner permission in requires()
     * excludes command blocks, and this check excludes players, including level 4 operators.
     */
    private static Command<CommandSourceStack> consoleOnly(Command<CommandSourceStack> command) {
        return context -> {
            if (context.getSource().getEntity() != null) {
                context.getSource().sendFailure(Component.literal("This command can only be run from console."));
                return 0;
            }
            return command.run(context);
        };
    }

    /**
     * Prints one line per user: {@code <name> online=<bool> last_login=<ISO-8601 UTC | never>}.
     * The reply is a single message because RCON joins separate messages without a newline.
     */
    private static int executeListUsers(CommandContext<CommandSourceStack> context, SimpleAuth mod) {
        CommandSourceStack source = context.getSource();
        try {
            List<Database.User> users = mod.getDatabase().listUsers();
            String lines = users.stream().map(user -> {
                ServerPlayer player = source.getServer().getPlayerList().getPlayer(user.username());
                boolean online = player != null && mod.isAuthenticated(player.getUUID());
                String lastLogin = user.lastLogin() == null
                    ? "never" : Instant.ofEpochMilli(user.lastLogin()).toString();
                return user.username() + " online=" + online + " last_login=" + lastLogin;
            }).collect(Collectors.joining("\n"));
            source.sendSuccess(() -> Component.literal(users.isEmpty() ? "No users" : lines), false);
            return users.size();
        } catch (Exception e) {
            source.sendFailure(Component.literal("§c✗ Failed to list users: " + e.getMessage() + "§r"));
            return 0;
        }
    }

    private static int executeRemoveUser(CommandContext<CommandSourceStack> context, SimpleAuth mod) {
        CommandSourceStack source = context.getSource();
        String username = StringArgument.getString(context, "player");
        try {
            if (!mod.getDatabase().removeUser(username)) {
                source.sendFailure(Component.literal("§c✗ No such user: " + username + "§r"));
                return 0;
            }
            SimpleAuth.LOGGER.info("USER_REMOVED: user={} by=console", username);

            ServerPlayer player = source.getServer().getPlayerList().getPlayer(username);
            if (player != null) {
                mod.unauthenticate(player.getUUID());
                player.connection.disconnect(Component.literal("§cYour account was removed."));
            }
            source.sendSuccess(() -> Component.literal("§a✓ Removed user " + username + "§r"), true);
            return 1;
        } catch (Exception e) {
            SimpleAuth.LOGGER.error("USER_REMOVE_FAILED: user={} error={}", username, e.getMessage());
            source.sendFailure(Component.literal("§c✗ Failed to remove user: " + e.getMessage() + "§r"));
            return 0;
        }
    }

    private static int executeSetPassword(CommandContext<CommandSourceStack> context, SimpleAuth mod) {
        CommandSourceStack source = context.getSource();

        // Only allow from console (server source with no entity)
        if (source.getEntity() != null) {
            source.sendFailure(Component.literal("§cThis command can only be run from console!§r"));
            return 0;
        }

        String username = StringArgument.getString(context, "player");
        String password = StringArgument.getString(context, "password");

        // Validate username
        String usernameError = InputValidator.validateUsername(username);
        if (usernameError != null) {
            source.sendFailure(Component.literal("§c✗ Invalid username: " + usernameError + "§r"));
            return 0;
        }

        // Validate password
        String passwordError = InputValidator.validatePassword(password);
        if (passwordError != null) {
            source.sendFailure(Component.literal("§c✗ Invalid password: " + passwordError + "§r"));
            return 0;
        }

        try {
            mod.getDatabase().setPassword(username, password);
            SimpleAuth.LOGGER.info("PASSWORD_SET: user={} by=console", username);
            source.sendSuccess(() -> Component.literal("§a✓ Password set for " + username + "§r"), true);
            return 1;
        } catch (Exception e) {
            SimpleAuth.LOGGER.error("PASSWORD_SET_FAILED: user={} error={}", username, e.getMessage());
            source.sendFailure(Component.literal("§c✗ Failed to set password: " + e.getMessage() + "§r"));
            return 0;
        }
    }

    private static int executeSetRemember(CommandContext<CommandSourceStack> context, SimpleAuth mod) {
        CommandSourceStack source = context.getSource();

        // Only allow from console (server source with no entity)
        if (source.getEntity() != null) {
            source.sendFailure(Component.literal("§cThis command can only be run from console!§r"));
            return 0;
        }

        String duration = StringArgument.getString(context, "duration");

        try {
            // Parse duration (e.g., "7d", "30d", "0d" to disable)
            if (!duration.endsWith("d")) {
                source.sendFailure(Component.literal("§c✗ Invalid format! Use: setrememberusers <days>d (e.g., 7d)§r"));
                return 0;
            }

            int days = Integer.parseInt(duration.substring(0, duration.length() - 1));

            if (days < 0) {
                source.sendFailure(Component.literal("§c✗ Days must be 0 or greater!§r"));
                return 0;
            }

            mod.getDatabase().setRememberDuration(days);

            if (days == 0) {
                SimpleAuth.LOGGER.info("CONFIG_CHANGE: remember_days=0 (disabled) by=console");
                source.sendSuccess(() -> Component.literal("§a✓ Remember users disabled§r"), true);
            } else {
                SimpleAuth.LOGGER.info("CONFIG_CHANGE: remember_days={} by=console", days);
                source.sendSuccess(() -> Component.literal("§a✓ Users will be remembered for " + days + " days§r"), true);
            }

            // Clean up expired sessions
            mod.getDatabase().cleanExpiredSessions();

            return 1;
        } catch (NumberFormatException e) {
            source.sendFailure(Component.literal("§c✗ Invalid number! Use: setrememberusers <days>d (e.g., 7d)§r"));
            return 0;
        } catch (Exception e) {
            source.sendFailure(Component.literal("§c✗ Failed to set remember duration: " + e.getMessage() + "§r"));
            return 0;
        }
    }

    private static int executeSetAuthTimeout(CommandContext<CommandSourceStack> context, SimpleAuth mod) {
        CommandSourceStack source = context.getSource();

        // Only allow from console (server source with no entity)
        if (source.getEntity() != null) {
            source.sendFailure(Component.literal("§cThis command can only be run from console!§r"));
            return 0;
        }

        String secondsStr = StringArgument.getString(context, "seconds");

        try {
            int seconds = Integer.parseInt(secondsStr);

            if (seconds < 10) {
                source.sendFailure(Component.literal("§c✗ Timeout must be at least 10 seconds!§r"));
                return 0;
            }

            if (seconds > 600) {
                source.sendFailure(Component.literal("§c✗ Timeout cannot exceed 600 seconds (10 minutes)!§r"));
                return 0;
            }

            mod.getDatabase().setAuthTimeout(seconds);
            SimpleAuth.LOGGER.info("CONFIG_CHANGE: auth_timeout_seconds={} by=console", seconds);
            source.sendSuccess(() -> Component.literal("§a✓ Authentication timeout set to " + seconds + " seconds§r"), true);

            return 1;
        } catch (NumberFormatException e) {
            source.sendFailure(Component.literal("§c✗ Invalid number! Use: setauthtimeout <seconds>§r"));
            return 0;
        } catch (Exception e) {
            source.sendFailure(Component.literal("§c✗ Failed to set auth timeout: " + e.getMessage() + "§r"));
            return 0;
        }
    }
}
