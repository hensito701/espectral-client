package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;
import es.spectral.menu.media.MediaPaths;
import es.spectral.menu.media.MediaPlayer;
import es.spectral.menu.media.MediaToast;
import es.spectral.menu.media.MediaTrack;

/**
 * Media Player configuration: library, playlists and transport controls.
 */
public class SuiteMediaScreen extends BaseSuiteScreen implements SuiteSheet {

    private enum Tab { LIBRARY, PLAYLISTS }

    private static final int ROW_H = 18;
    private static final int BUTTON_H = 18;
    private static final int FIELD_H = 18;
    private static final int HEADER_H = SuiteTheme.HEADER_H;

    private final Screen parent;
    private Tab tab = Tab.LIBRARY;
    private int page;
    private int pageSize = 4;
    private int lastPages = 1;
    private int nowPlayingW;

    private final List<Button> rowButtons = new ArrayList<>();
    private final List<Button> addButtons = new ArrayList<>();
    private final List<MediaTrack> rowTracks = new ArrayList<>();
    private final List<Button> playlistButtons = new ArrayList<>();
    private final List<Button> rowControls = new ArrayList<>();
    private TextLabel emptyLabel;
    private TextLabel headerLabel;
    private TextLabel nowPlayingLabel;
    private TextLabel countLabel;
    private Button pagerPrev;
    private Button pagerNext;
    private TextLabel pagerLabel;

    private String selectedPlaylist;
    private String pendingAddTrack;
    private String draftName;
    private EditBox nameBox;
    private volatile boolean refreshQueued;
    private Button playButton;
    private String playKeyShown;

    public SuiteMediaScreen(Screen parent) {
        super(Compat.translatable("espectral.media.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        MediaPlayer player = MediaPlayer.get();
        player.reloadSettings();
        this.clearSuiteWidgets();
        this.rowButtons.clear();
        this.addButtons.clear();
        this.rowTracks.clear();
        this.playlistButtons.clear();
        this.rowControls.clear();
        this.playKeyShown = null;

        int innerX = SuiteTheme.panelX(this.width) + SuiteTheme.MARGIN;
        int innerW = SuiteTheme.panelWidth(this.width) - 2 * SuiteTheme.MARGIN;
        int y = SuiteTheme.PANEL_TOP + SuiteTheme.PAD;

        this.headerLabel = this.addLabel(innerX, y, innerW, HEADER_H, Compat.empty(), false);
        y += HEADER_H + 2;

        int halfW = (innerW - SuiteTheme.GAP) / 2;
        this.addSuiteWidget(Compat.button(innerX, y, halfW, SuiteTheme.CAT_H,
                Compat.translatable("espectral.media.tab.library"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMediaScreen.this.tab = Tab.LIBRARY;
                        SuiteMediaScreen.this.page = 0;
                        SuiteMediaScreen.this.rebuildSuiteWidgets();
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + halfW + SuiteTheme.GAP, y, halfW, SuiteTheme.CAT_H,
                Compat.translatable("espectral.media.tab.playlists"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMediaScreen.this.tab = Tab.PLAYLISTS;
                        SuiteMediaScreen.this.selectedPlaylist = null;
                        SuiteMediaScreen.this.page = 0;
                        SuiteMediaScreen.this.rebuildSuiteWidgets();
                    }
                }));
        y += SuiteTheme.CAT_H + 2;

        int footerY = SuiteTheme.footerY(this.height);
        int rowsBottom = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H - 2;

        this.nowPlayingW = innerW;
        this.nowPlayingLabel = this.addLabel(innerX, y, innerW, 12, Compat.empty(), false);
        y += 12;

        int ctlW = (innerW - 3 * SuiteTheme.GAP) / 4;
        this.addSuiteWidget(Compat.button(innerX, y, ctlW, BUTTON_H,
                Compat.translatable("espectral.media.prev"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) { MediaPlayer.get().previous(); }
                }));
        this.playButton = this.addSuiteWidget(Compat.button(innerX + ctlW + SuiteTheme.GAP, y, ctlW, BUTTON_H,
                Compat.translatable(playLabelKey()), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) { MediaPlayer.get().togglePlayPause(); }
                }));
        this.addSuiteWidget(Compat.button(innerX + 2 * (ctlW + SuiteTheme.GAP), y, ctlW, BUTTON_H,
                Compat.translatable("espectral.media.next"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) { MediaPlayer.get().next(); }
                }));
        this.addSuiteWidget(Compat.button(innerX + 3 * (ctlW + SuiteTheme.GAP), y, ctlW, BUTTON_H,
                Compat.literal(repeatLabel()), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().cycleRepeat();
                        Compat.setButtonLabel(b, Compat.literal(repeatLabel()));
                    }
                }));
        y += BUTTON_H + 2;

        this.addSuiteWidget(Compat.slider(innerX, y, innerW, BUTTON_H, MediaPlayer.get().volume(),
                new DoubleFunction<Component>() {
                    @Override
                    public Component apply(double v) {
                        return Compat.append(Compat.translatable("espectral.media.volume"),
                                Compat.literal(": " + Math.round(v * 100.0) + "%"));
                    }
                },
                new DoubleConsumer() {
                    @Override
                    public void accept(double v) {
                        MediaPlayer.get().setVolume((float) v);
                    }
                }));
        y += BUTTON_H + 2;

        int thirdW = (innerW - 2 * SuiteTheme.GAP) / 3;
        this.addSuiteWidget(Compat.button(innerX, y, thirdW, BUTTON_H,
                Compat.translatable(MediaPlayer.get().shuffle()
                        ? "espectral.media.shuffle.on" : "espectral.media.shuffle"),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().toggleShuffle();
                        Compat.setButtonLabel(b, Compat.translatable(MediaPlayer.get().shuffle()
                                ? "espectral.media.shuffle.on" : "espectral.media.shuffle"));
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + thirdW + SuiteTheme.GAP, y, thirdW, BUTTON_H,
                Compat.translatable(MediaPlayer.get().duckMusic()
                        ? "espectral.media.duck.on" : "espectral.media.duck.off"),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().setDuckMusic(!MediaPlayer.get().duckMusic());
                        Compat.setButtonLabel(b, Compat.translatable(MediaPlayer.get().duckMusic()
                                ? "espectral.media.duck.on" : "espectral.media.duck.off"));
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + 2 * (thirdW + SuiteTheme.GAP), y, thirdW, BUTTON_H,
                Compat.translatable("espectral.media.refresh"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().refreshLibrary(new Runnable() {
                            @Override
                            public void run() { SuiteMediaScreen.this.refreshQueued = true; }
                        });
                        SuiteMediaScreen.this.refresh();
                    }
                }));
        y += BUTTON_H + 2;

        int rowsTop = y;
        if (this.tab == Tab.LIBRARY) {
            initLibrary(innerX, innerW, rowsTop, rowsBottom, footerY);
        } else {
            initPlaylists(innerX, innerW, rowsTop, rowsBottom, footerY);
        }
        this.refresh();
        if (!MediaPlayer.get().library().isScanning()
                && MediaPlayer.get().library().tracks().isEmpty()) {
            MediaPlayer.get().refreshLibrary(new Runnable() {
                @Override
                public void run() { SuiteMediaScreen.this.refreshQueued = true; }
            });
        }
    }

    private void initLibrary(int innerX, int innerW, int rowsTop, int rowsBottom, int footerY) {
        this.pageSize = Math.max(1, (rowsBottom - rowsTop) / ROW_H);
        for (int i = 0; i < this.pageSize; i++) {
            final int slot = i;
            Button row = Compat.button(innerX, rowsTop + i * ROW_H, innerW - ROW_H, ROW_H - 2,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            if (slot < SuiteMediaScreen.this.rowTracks.size()) {
                                MediaPlayer.get().playQueue("", allIds());
                                MediaPlayer.get().playTrack(SuiteMediaScreen.this.rowTracks.get(slot));
                            }
                        }
                    });
            this.rowButtons.add(row);
            this.addSuiteWidget(row);

            Button add = Compat.button(innerX + innerW - ROW_H + 2, rowsTop + i * ROW_H, ROW_H - 2, ROW_H - 2,
                    Compat.literal("+"), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            if (slot < SuiteMediaScreen.this.rowTracks.size()) {
                                SuiteMediaScreen.this.pendingAddTrack = SuiteMediaScreen.this.rowTracks.get(slot).id();
                                SuiteMediaScreen.this.tab = Tab.PLAYLISTS;
                                SuiteMediaScreen.this.selectedPlaylist = null;
                                SuiteMediaScreen.this.page = 0;
                                SuiteMediaScreen.this.rebuildSuiteWidgets();
                            }
                        }
                    });
            this.setTooltip(add, Compat.translatable("espectral.media.addto"));
            this.addButtons.add(add);
            this.addSuiteWidget(add);
        }
        this.emptyLabel = this.addLabel(innerX, rowsTop + 2, innerW, 12, Compat.empty(), true);
        initPagerAndFooter(innerX, innerW, footerY, true);
    }

    private void initPlaylists(int innerX, int innerW, int rowsTop, int rowsBottom, int footerY) {
        this.pageSize = Math.max(1, (rowsBottom - rowsTop) / ROW_H);
        final MediaPlayer.Playlist playlist = MediaPlayer.get().playlistById(this.selectedPlaylist);
        if (playlist == null) {
            for (int i = 0; i < this.pageSize; i++) {
                final int slot = i;
                Button row = Compat.button(innerX, rowsTop + i * ROW_H, innerW, ROW_H - 2,
                        Compat.empty(), new Button.OnPress() {
                            @Override
                            public void onPress(Button b) {
                                List<MediaPlayer.Playlist> all = MediaPlayer.get().playlists();
                                int index = SuiteMediaScreen.this.page * SuiteMediaScreen.this.pageSize + slot;
                                if (index >= all.size()) {
                                    return;
                                }
                                MediaPlayer.Playlist target = all.get(index);
                                if (SuiteMediaScreen.this.pendingAddTrack != null) {
                                    MediaPlayer.get().addToPlaylist(target.id(), SuiteMediaScreen.this.pendingAddTrack);
                                    SuiteMediaScreen.this.pendingAddTrack = null;
                                    SuiteMediaScreen.this.tab = Tab.LIBRARY;
                                    SuiteMediaScreen.this.page = 0;
                                    SuiteMediaScreen.this.rebuildSuiteWidgets();
                                    return;
                                }
                                SuiteMediaScreen.this.selectedPlaylist = target.id();
                                SuiteMediaScreen.this.draftName = target.name();
                                SuiteMediaScreen.this.page = 0;
                                SuiteMediaScreen.this.rebuildSuiteWidgets();
                            }
                        });
                this.playlistButtons.add(row);
                this.addSuiteWidget(row);
            }
            this.countLabel = this.addLabel(innerX, rowsTop + 2, innerW, 12, Compat.empty(), true);
            initPagerAndFooter(innerX, innerW, footerY, false);
            return;
        }

        this.nameBox = Compat.editBox(this.font, innerX, rowsTop, innerW - 60, FIELD_H,
                Compat.translatable("espectral.media.rename"));
        this.nameBox.setValue(this.draftName == null ? playlist.name() : this.draftName);
        this.nameBox.setMaxLength(40);
        this.nameBox.setResponder(new Consumer<String>() {
            @Override
            public void accept(String value) { SuiteMediaScreen.this.draftName = value; }
        });
        this.addSuiteWidget(this.nameBox);
        this.addSuiteWidget(Compat.button(innerX + innerW - 56, rowsTop, 56, FIELD_H,
                Compat.literal("\u2713"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().renamePlaylist(playlist.id(), SuiteMediaScreen.this.draftName);
                        SuiteMediaScreen.this.rebuildSuiteWidgets();
                    }
                }));
        int tracksTop = rowsTop + FIELD_H + 2;

        int detailRows = Math.max(1, (rowsBottom - tracksTop) / ROW_H);
        for (int i = 0; i < detailRows; i++) {
            final int slot = i;
            Button row = Compat.button(innerX, tracksTop + i * ROW_H, innerW - 56, ROW_H - 2,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            MediaPlayer.get().playQueue(playlist.id(), playlist.tracks());
                        }
                    });
            this.playlistButtons.add(row);
            this.addSuiteWidget(row);
            final int index = this.page * detailRows + slot;
            int bx = innerX + innerW - 54;
            this.rowControls.add(this.addSuiteWidget(Compat.button(bx, tracksTop + i * ROW_H, 18, ROW_H - 2,
                    Compat.literal("\u25B2"), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            MediaPlayer.get().moveInPlaylist(playlist.id(), index, -1);
                            SuiteMediaScreen.this.refresh();
                        }
                    })));
            this.rowControls.add(this.addSuiteWidget(Compat.button(bx + 18, tracksTop + i * ROW_H, 18, ROW_H - 2,
                    Compat.literal("\u25BC"), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            MediaPlayer.get().moveInPlaylist(playlist.id(), index, 1);
                            SuiteMediaScreen.this.refresh();
                        }
                    })));
            this.rowControls.add(this.addSuiteWidget(Compat.button(bx + 36, tracksTop + i * ROW_H, 18, ROW_H - 2,
                    Compat.literal("\u2715"), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            if (index < playlist.tracks().size()) {
                                MediaPlayer.get().removeFromPlaylist(playlist.id(), playlist.tracks().get(index));
                            }
                            SuiteMediaScreen.this.rebuildSuiteWidgets();
                        }
                    })));
        }
        this.emptyLabel = this.addLabel(innerX, tracksTop + 2, innerW, 12,
                Compat.translatable("espectral.media.playlist.empty"), true);
        this.countLabel = null;
        this.pagerPrev = null;
        this.pagerNext = null;
        this.pagerLabel = null;

        int bw = (innerW - 2 * SuiteTheme.GAP) / 3;
        this.addSuiteWidget(Compat.button(innerX, footerY, bw, BUTTON_H,
                Compat.translatable("espectral.media.play"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().playQueue(playlist.id(), playlist.tracks());
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + bw + SuiteTheme.GAP, footerY, bw, BUTTON_H,
                Compat.translatable("espectral.suite.back"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMediaScreen.this.selectedPlaylist = null;
                        SuiteMediaScreen.this.rebuildSuiteWidgets();
                    }
                }));
        Button deleteBtn = Compat.button(innerX + 2 * (bw + SuiteTheme.GAP), footerY, bw, BUTTON_H,
                Compat.translatable("espectral.media.delete"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        MediaPlayer.get().deletePlaylist(playlist.id());
                        SuiteMediaScreen.this.selectedPlaylist = null;
                        SuiteMediaScreen.this.rebuildSuiteWidgets();
                    }
                });
        this.setTooltip(deleteBtn, Compat.translatable("espectral.media.delete.message", playlist.name()));
        this.addSuiteWidget(deleteBtn);
    }

    private void cancelPick() {
        if (this.pendingAddTrack == null) {
            return;
        }
        this.pendingAddTrack = null;
        this.tab = Tab.LIBRARY;
        this.page = 0;
        this.rebuildSuiteWidgets();
    }

    private void initPagerAndFooter(int innerX, int innerW, int footerY, final boolean library) {
        int pagerY = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H;
        int pagerW = 40;
        this.pagerPrev = this.addSuiteWidget(Compat.button(innerX, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.prev"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMediaScreen.this.page = Math.max(0, SuiteMediaScreen.this.page - 1);
                        SuiteMediaScreen.this.refresh();
                    }
                }));
        this.pagerNext = this.addSuiteWidget(Compat.button(innerX + innerW - pagerW, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.next"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMediaScreen.this.page = Math.min(SuiteMediaScreen.this.lastPages - 1, SuiteMediaScreen.this.page + 1);
                        SuiteMediaScreen.this.refresh();
                    }
                }));
        this.pagerLabel = this.addLabel(innerX + pagerW + SuiteTheme.GAP, pagerY,
                innerW - 2 * (pagerW + SuiteTheme.GAP), SuiteTheme.PAGER_H, Compat.empty(), true);

        int bw = (innerW - 2 * SuiteTheme.GAP) / 3;
        this.addSuiteWidget(Compat.button(innerX, footerY, bw, BUTTON_H,
                Compat.translatable(library ? "espectral.media.openfolder" : "espectral.media.new"),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        if (library) {
                            MediaPaths.openFolder();
                        } else {
                            MediaPlayer.Playlist created = MediaPlayer.get().createPlaylist(
                                    Compat.translatable("espectral.media.newlist",
                                            MediaPlayer.get().playlists().size() + 1).getString());
                            if (created != null && SuiteMediaScreen.this.pendingAddTrack != null) {
                                MediaPlayer.get().addToPlaylist(created.id(), SuiteMediaScreen.this.pendingAddTrack);
                                SuiteMediaScreen.this.pendingAddTrack = null;
                                SuiteMediaScreen.this.tab = Tab.LIBRARY;
                                SuiteMediaScreen.this.page = 0;
                            } else if (created != null) {
                                SuiteMediaScreen.this.selectedPlaylist = created.id();
                                SuiteMediaScreen.this.draftName = created.name();
                            }
                            SuiteMediaScreen.this.rebuildSuiteWidgets();
                        }
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + bw + SuiteTheme.GAP, footerY, bw, BUTTON_H,
                Compat.translatable("espectral.suite.back"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        if (SuiteMediaScreen.this.pendingAddTrack != null) {
                            SuiteMediaScreen.this.cancelPick();
                        } else {
                            SuiteMediaScreen.this.onClose();
                        }
                    }
                }));
        Button credits = Compat.button(innerX + 2 * (bw + SuiteTheme.GAP), footerY, bw, BUTTON_H,
                Compat.translatable("espectral.media.credits.button"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) { }
                });
        this.setTooltip(credits, Compat.translatable("espectral.media.credits"));
        this.addSuiteWidget(credits);
    }

    private List<String> allIds() {
        List<String> ids = new ArrayList<>();
        for (MediaTrack track : MediaPlayer.get().library().tracks()) {
            ids.add(track.id());
        }
        return ids;
    }

    private static String repeatLabel() {
        String rep = MediaPlayer.get().repeat();
        if (MediaPlayer.REPEAT_ALL.equals(rep)) {
            return Compat.translatable("espectral.media.repeat.all").getString();
        }
        if (MediaPlayer.REPEAT_ONE.equals(rep)) {
            return Compat.translatable("espectral.media.repeat.one").getString();
        }
        return Compat.translatable("espectral.media.repeat.off").getString();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.refreshQueued) {
            this.refreshQueued = false;
            this.refresh();
        }
        if (this.nowPlayingLabel != null) {
            this.nowPlayingLabel.setMessage(nowPlayingLine());
        }
        String playKey = playLabelKey();
        if (this.playButton != null && !playKey.equals(this.playKeyShown)) {
            this.playKeyShown = playKey;
            Compat.setButtonLabel(this.playButton, Compat.translatable(playKey));
        }
    }

    private static String playLabelKey() {
        MediaPlayer player = MediaPlayer.get();
        return player.isPlaying() && !player.isPaused() ? "espectral.media.pause" : "espectral.media.play";
    }

    private Component nowPlayingLine() {
        MediaPlayer player = MediaPlayer.get();
        MediaTrack track = player.current();
        if (track == null) {
            return Compat.translatable("espectral.media.nowplaying.none");
        }
        String clock = MediaToast.clock(player.elapsedMs()) + " / "
                + (track.durationMs() > 0 ? MediaToast.clock(track.durationMs()) : "--:--");
        String head = Compat.translatable("espectral.media.nowplaying").getString() + ": ";
        String tail = "  (" + clock + ")";
        String name = track.displayName();
        int room = this.nowPlayingW - this.font.width(head) - this.font.width(tail);
        if (this.font.width(name) > room) {
            name = Compat.substrByWidth(this.font, name, Math.max(0, room - this.font.width("..."))) + "...";
        }
        return Compat.literal(head + name + tail);
    }

    private void refresh() {
        MediaPlayer player = MediaPlayer.get();
        if (this.headerLabel != null) {
            this.headerLabel.setMessage(this.pendingAddTrack == null
                    ? Compat.translatable("espectral.media.title")
                    : Compat.translatable("espectral.media.addto"));
        }
        if (this.tab == Tab.LIBRARY) {
            List<MediaTrack> tracks = player.library().tracks();
            this.lastPages = Math.max(1, (tracks.size() + this.pageSize - 1) / this.pageSize);
            this.page = Math.min(Math.max(0, this.page), this.lastPages - 1);
            this.rowTracks.clear();
            for (int i = this.page * this.pageSize;
                    i < tracks.size() && this.rowTracks.size() < this.pageSize; i++) {
                this.rowTracks.add(tracks.get(i));
            }
            for (int i = 0; i < this.rowButtons.size(); i++) {
                Button button = this.rowButtons.get(i);
                boolean filled = i < this.rowTracks.size();
                if (filled) {
                    MediaTrack track = this.rowTracks.get(i);
                    Compat.setButtonLabel(button, Compat.literal(track.displayName()));
                    this.setTooltip(button, Compat.literal(track.id()));
                }
                button.visible = filled;
                if (i < this.addButtons.size()) {
                    this.addButtons.get(i).visible = filled;
                }
            }
            this.emptyLabel.visible = tracks.isEmpty();
            this.emptyLabel.setMessage(Compat.translatable(player.library().isScanning()
                    ? "espectral.media.scanning" : "espectral.media.empty"));
        } else {
            MediaPlayer.Playlist playlist = player.playlistById(this.selectedPlaylist);
            List<MediaPlayer.Playlist> all = player.playlists();
            if (playlist == null) {
                this.lastPages = Math.max(1, (all.size() + this.pageSize - 1) / this.pageSize);
                this.page = Math.min(Math.max(0, this.page), this.lastPages - 1);
                for (int i = 0; i < this.playlistButtons.size(); i++) {
                    Button button = this.playlistButtons.get(i);
                    int index = this.page * this.pageSize + i;
                    if (index < all.size()) {
                        MediaPlayer.Playlist entry = all.get(index);
                        Compat.setButtonLabel(button, Compat.append(
                                Compat.literal(entry.name() + " - "),
                                Compat.translatable("espectral.media.playlist.tracks", entry.tracks().size())));
                        button.visible = true;
                    } else {
                        button.visible = false;
                    }
                }
                if (this.countLabel != null) {
                    this.countLabel.visible = all.isEmpty();
                    this.countLabel.setMessage(Compat.translatable("espectral.media.playlist.empty"));
                }
                if (this.emptyLabel != null) {
                    this.emptyLabel.visible = false;
                }
            } else {
                List<String> ids = playlist.tracks();
                int rows = this.playlistButtons.size();
                for (int i = 0; i < rows; i++) {
                    Button button = this.playlistButtons.get(i);
                    int index = this.page * rows + i;
                    boolean filled = index < ids.size();
                    if (filled) {
                        MediaTrack track = player.library().byId(ids.get(index));
                        Compat.setButtonLabel(button, Compat.literal(track != null
                                ? track.displayName() : ids.get(index) + " \u26A0"));
                    }
                    button.visible = filled;
                    for (int c = i * 3; c < i * 3 + 3 && c < this.rowControls.size(); c++) {
                        this.rowControls.get(c).visible = filled;
                    }
                }
                if (this.emptyLabel != null) {
                    this.emptyLabel.visible = ids.isEmpty();
                }
            }
        }
        boolean paged = this.lastPages > 1 && this.pagerPrev != null;
        if (this.pagerPrev != null) {
            this.pagerPrev.visible = paged;
            this.pagerNext.visible = paged;
            this.pagerLabel.visible = paged;
            if (paged) {
                this.pagerLabel.setMessage(Compat.translatable("espectral.suite.page",
                        this.page + 1, this.lastPages));
            }
        }
    }

    @Override
    public void paintSheet(Object gfx, int width, int height, Font font) {
        SuitePainter.paintSheet(gfx, width, height);
        int innerX = SuiteTheme.panelX(width) + SuiteTheme.MARGIN;
        int y = SuiteTheme.footerY(height) - SuiteTheme.GAP - SuiteTheme.PAGER_H - 11;
        Compat.uiText(gfx, font, Compat.literal(MediaPaths.musicDir().toString()),
                innerX, y, SuiteTheme.TEXT_DIM, false);
    }

    @Override
    public void onClose() {
        Minecraft minecraft = Minecraft.getInstance();
        if (this.parent != null && minecraft != null) {
            Compat.open(minecraft, this.parent);
            return;
        }
        super.onClose();
    }
}
