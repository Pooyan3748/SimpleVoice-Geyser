package io.github.theodoremeyer.simplevoicegeyser.core.geyser;

import de.maxhenkel.voicechat.api.Group;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.commands.CommandArgs;
import io.github.theodoremeyer.simplevoicegeyser.core.managers.GroupManager;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.geysermc.cumulus.component.DropdownComponent;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.Form;
import org.geysermc.cumulus.form.SimpleForm;

import java.util.List;

/**
 * Handle Cumulus forms
 */
public final class FormHandler {

    /**
     * Interface to SVC Groups
     */
    private final GroupManager groupManager;

    /**
     * Entry to set up Cumulus forms
     * @param manager the Group Manager
     */
    FormHandler(GroupManager manager) {
        this.groupManager = manager;
    }

    /**
     * Group System
     * @param player the player
     * @return whether it successfully opened
     */
    public boolean openCommand(SvgPlayer player) {
        boolean isAdmin = player.hasPermission("svg.admin");
        Form form = SimpleForm.builder()
                .title("Simple Voice Chat (SVG)")
                .button("Groups")
                .button("Set Password")
                .button("Options")
                .optionalButton("Admin Menu", isAdmin)
                .validResultHandler(response -> {
                    int choice = response.clickedButtonId();
                    player.execute(() -> {
                        switch (choice) {
                            case 0 -> groups(player);
                            case 1 -> setPassword(player);
                            case 2 -> options(player);
                            case 3 -> adminMenu(player);
                        }
                    });
                })
                .build();
        GeyserHook.sendForm(player.getUniqueId(), form);
        return true;
    }

    /**
     * Creates a window for the player to easily join and create groups with desired parms
     * @param player the player to open for.
     */
    private void groups(SvgPlayer player) {
        String title = "Groups";
        Form form;
        if (groupManager.isInGroup(player)) {
            form = SimpleForm.builder()
                    .title(title)
                    .content("Group Name: " + groupManager.getJoinedGroupName(player).orElse("Player Not in Group"))
                    .button("Invite")
                    .button("Leave")
                    .validResultHandler(response -> {
                        int choice = response.clickedButtonId();
                        player.execute(() -> {
                            switch (choice) {
                                case 0 -> {
                                    Form tempform = SimpleForm.builder()
                                            .title("Invite")
                                            .content(groupManager.getJoinedGroupName(player)
                                                    .map(name -> "Ask your friend to run /svg jgroup " + name
                                                            + ". Share any group password privately.")
                                                    .orElse("You have left this group."))
                                            .build();
                                    GeyserHook.sendForm(player.getUniqueId(), tempform);
                                }
                                case 1 -> groupManager.leaveGroup(player);
                            }
                        });
                    })
                    .build();
        } else {
            form = SimpleForm.builder()
                    .title(title)
                    .button("Join")
                    .button("Create")
                    .validResultHandler(response -> {
                        int choice = response.clickedButtonId();
                        player.execute(() -> {
                            switch (choice) {
                                case 0 -> joinGroup(player);
                                case 1 -> createGroup(player);
                            }
                        });
                    })
                    .build();
        }
        GeyserHook.sendForm(player.getUniqueId(), form);
    }

    /**
     * Point players to the controls owned by their web client.
     * @param player the player to open for.
     */
    private static void options(SvgPlayer player) {
        Form form = SimpleForm.builder()
                .title("Options")
                .content("Choose your microphone on the web join screen. Use the mute button in the web client during a call.")
                .build();
        GeyserHook.sendForm(player.getUniqueId(), form);
    }

    /**
     * Allow a bedrock player to create Groups using forms
     * @param player the player
     */
    private void createGroup(SvgPlayer player) {

        List<String> groupTypes = List.of("Normal", "Open", "Isolated");

        Form form = CustomForm.builder()
                .title("Create a Group")
                .input("Group Name", "name")
                .input("password", "password (Optional)")
                .dropdown("Group Type", groupTypes, 0)
                .toggle("Persistent")
                .validResultHandler((s, e) -> {
                    String gName = e.next();
                    String pswd = e.next();
                    int typeIndex = e.next();
                    boolean persistent = e.next();

                    if (typeIndex < 0 || typeIndex >= groupTypes.size()) return;
                    Group.Type type = switch (typeIndex) {
                        case 0 -> Group.Type.NORMAL;
                        case 1 -> Group.Type.OPEN;
                        default -> Group.Type.ISOLATED;
                    };
                    player.execute(() -> groupManager.createGroup(player, gName, pswd, type, persistent, false));
                })
                .build();

        GeyserHook.sendForm(player.getUniqueId(), form);
    }

    /**
     * Allow a bedrock player to join Groups using forms
     * @param player the player
     */
    private void joinGroup(SvgPlayer player) {

        DropdownComponent.@NonNull Builder dropdown = DropdownComponent.builder("Group Name");
        List<String> names = List.copyOf(groupManager.getGroupNames());
        for (String string : names) {
            dropdown.option(string);
        }

        Form form = CustomForm.builder()
                .title("Join Group")
                .dropdown(dropdown)
                .input("password", "password")
                .validResultHandler(response -> {
                    int dropdownIndex = response.next();
                    if (dropdownIndex < 0 || dropdownIndex >= names.size()) return;
                    String gName = names.get(dropdownIndex);
                    String pswd = response.asInput(1);

                    player.execute(() -> groupManager.joinGroup(player, gName, pswd));
                })
                .build();

        GeyserHook.sendForm(player.getUniqueId(), form);
    }

    /**
     * Allow a bedrock player to set their password using forms
     * @param p the player
     */
    public void setPassword(SvgPlayer p) {
        Form form = CustomForm.builder()
                .title("Set SVG Password")
                .input("Password (between 8-32 characters)", "password")
                .validResultHandler((e) -> {
                    String password = e.next();

                    p.execute(() -> SvgCore.getPasswordManager().setPassword(p, password));
                })
                .build();
        GeyserHook.sendForm(p.getUniqueId(), form);
    }

    /**
     * The admin menu
     * @param p the player that uses admin
     */
    public void adminMenu(SvgPlayer p) {
        DropdownComponent.@NonNull Builder dropdown = DropdownComponent.builder("Commands");
        dropdown.option("Reload Config");
        dropdown.option("Check for Updates");

        Form form = CustomForm.builder()
                .title("Admin Menu")
                .label("Select a command to execute.")
                .dropdown(dropdown)
                .validResultHandler((e) -> {
                    int choice = e.next();
                    p.execute(() -> {
                        switch (choice) {
                            case 0 -> SvgCore.getCommand().execute(new CommandArgs("reload", p));
                            case 1 -> SvgCore.getCommand().execute(new CommandArgs("checkUpdate", p));
                        }
                    });
                })
                .build();
        GeyserHook.sendForm(p.getUniqueId(), form);
    }
}
