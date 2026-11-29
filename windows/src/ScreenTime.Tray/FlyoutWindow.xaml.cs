using System.Runtime.InteropServices;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using ScreenTime.Core.Tray;
using ScreenTime.Core.Update;
using Windows.Graphics;

namespace ScreenTime.Tray;

/// <summary>
/// The flyout (docs/SPEC.md §16.3): opens above the tray on a left click, hides when it loses focus, and counts down
/// every second while it is open. Ask for more time and Message open as panels in the same window, with the same
/// options as Android (§16.2), and send through <see cref="TrayModel.Sender"/>. I'm the parent opens the parent mode
/// panel (§12.3): ask the parents, or the parent code (checked by the service), then how long; while parent mode is
/// on, End now replaces the kid's buttons.
/// </summary>
public sealed partial class FlyoutWindow : Window
{
    private const int WidthDip = 360, HeightDip = 440, TallHeightDip = 560, MarginDip = 12;
    private const int MaxChars = 160;

    private readonly TrayModel _model;
    private readonly DispatcherQueueTimer _timer;
    private readonly DispatcherQueueTimer _answerTimer;
    private long _hiddenAt;
    private int _askMinutes = 15;
    private int _anchorX, _anchorY;
    private string _ownId = Guid.NewGuid().ToString();
    private bool _sending;
    private long _updateCheckEndedAt;
    private string? _updatesPrevious;

    internal FlyoutWindow(TrayModel model)
    {
        _model = model;
        InitializeComponent();
        SystemBackdrop = new MicaBackdrop();

        var presenter = OverlappedPresenter.Create();
        presenter.IsResizable = false;
        presenter.IsMaximizable = false;
        presenter.IsMinimizable = false;
        presenter.IsAlwaysOnTop = true;
        presenter.SetBorderAndTitleBar(true, false);
        AppWindow.SetPresenter(presenter);
        AppWindow.IsShownInSwitchers = false;
        AppWindow.Closing += (_, e) =>
        {
            e.Cancel = true;
            Hide();
        };
        Activated += (_, e) =>
        {
            if (e.WindowActivationState == WindowActivationState.Deactivated && !Pinned) Hide();
        };

        // Counts down every second, only while the flyout is open.
        _timer = DispatcherQueue.CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(1);
        _timer.Tick += (_, _) => Render();
        // An answer shows for 4 s (§16.2), a caught card for 8 s (§14).
        _answerTimer = DispatcherQueue.CreateTimer();
        _answerTimer.Interval = TimeSpan.FromSeconds(4);
        _answerTimer.IsRepeating = false;
        _answerTimer.Tick += (_, _) => AnswerCard.Visibility = Visibility.Collapsed;
        _model.Changed += Render;
        _model.UpdatesChanged += RenderUpdates;
        _model.AnswerReceived += ShowAnswer;
        _model.ParentModeRefused += ShowParentNo;
        _model.CaughtReceived += ShowCaught;
        _model.MessagesChanged += RenderMessages;
        Render();
    }

    public bool IsOpen => AppWindow.IsVisible;

    /// <summary>Stays open when it loses focus: only for <c>--open</c>, so a test run can press its buttons.</summary>
    public bool Pinned { get; set; }

    /// <summary>Opens the flyout above the point the tray gave (physical pixels), or closes it when it is open.</summary>
    public void Toggle(int x, int y)
    {
        // A click on the icon first takes the focus away, which hides the flyout; that click must not reopen it.
        if (IsOpen || Environment.TickCount64 - _hiddenAt < 300)
        {
            Hide();
            return;
        }
        ShowAt(x, y);
    }

    /// <summary>Opens the flyout above (x, y) on the main panel, or on "ask", "message" or "parent" (for screenshots and test runs).</summary>
    public void ShowAt(int x, int y, string panel = "main")
    {
        _anchorX = x;
        _anchorY = y;
        Render();
        switch (panel)
        {
            case "ask": OpenAsk(); break;
            case "message": OpenMessage(); break;
            case "parent": OpenParent(); break;
            case "updates": OpenUpdates(); break;
            default: ShowPanel(MainPanel); break;
        }
        Place();
        AppWindow.Show();
        Activate();
        SetForegroundWindow(WinRT.Interop.WindowNative.GetWindowHandle(this));
        _timer.Start();
    }

    /// <summary>
    /// Sizes and moves the flyout above the tray point: 360 × 440, or 560 high while a message card or Messages is up
    /// (docs/SPEC.md §12.13), so nothing is cut off.
    /// </summary>
    private void Place()
    {
        var area = DisplayArea.GetFromPoint(new PointInt32(_anchorX, _anchorY), DisplayAreaFallback.Nearest).WorkArea;
        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        // Move to the right screen first, so the size uses that screen's scale.
        if (!AppWindow.IsVisible) AppWindow.Move(new PointInt32(area.X, area.Y));
        var scale = GetDpiForWindow(hwnd) / 96.0;
        var tall = MessagePanel.Visibility == Visibility.Visible
            || (MainPanel.Visibility == Visibility.Visible && MessageCard.Visibility == Visibility.Visible);
        var w = (int)Math.Round(WidthDip * scale);
        var h = (int)Math.Round((tall ? TallHeightDip : HeightDip) * scale);
        var m = (int)Math.Round(MarginDip * scale);
        AppWindow.Resize(new SizeInt32(w, h));
        var left = Math.Clamp(_anchorX - w / 2, area.X + m, area.X + area.Width - w - m);
        // The taskbar is usually at the bottom; when the click is above the work area's middle it is at the top.
        var top = _anchorY < area.Y + area.Height / 2 ? area.Y + m : area.Y + area.Height - h - m;
        AppWindow.Move(new PointInt32(left, top));
    }

    public void Hide()
    {
        if (!AppWindow.IsVisible) return;
        _timer.Stop();
        AppWindow.Hide();
        _hiddenAt = Environment.TickCount64;
    }

    private void Render()
    {
        if (_model.Status is not { } s) return;
        var left = _model.LeftSecNow();
        TitleText.Text = s.Title;
        BigText.Text = s.BigText(left);
        CaptionText.Text = s.Caption();
        Bar.Value = s.Progress(left);
        Bar.Foreground = Brush(LevelBrushKey(s.Level(left)));
        var subline = s.Subline();
        SublineText.Text = subline ?? "";
        SublineText.Visibility = subline is null ? Visibility.Collapsed : Visibility.Visible;
        SyncedText.Text = s.SyncedText(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());

        var waiting = s.WaitingText();
        WaitingText.Text = waiting ?? "";
        if (waiting is null && WaitingRow.Visibility == Visibility.Visible)
        {
            WaitingRow.Visibility = Visibility.Collapsed;
            Pulse.Stop();
        }
        else if (waiting is not null && WaitingRow.Visibility == Visibility.Collapsed)
        {
            WaitingRow.Visibility = Visibility.Visible;
            Pulse.Begin();
        }

        var canSend = _model.Sender is not null;
        AskButton.IsEnabled = canSend && waiting is null;
        MessageButton.IsEnabled = canSend;
        _model.ExampleMessages();
        MessageButton.Content = TrayMessageText.ButtonText(TrayMessageText.UnreadCount(_model.Messages));
        ParentButton.IsEnabled = canSend;
        // Parent mode: End now in place of the kid's buttons (§12.3, as on Android).
        var kidButtons = s.ParentMode ? Visibility.Collapsed : Visibility.Visible;
        AskButton.Visibility = kidButtons;
        MessageButton.Visibility = kidButtons;
        ParentButton.Visibility = kidButtons;
        EndNowButton.Visibility = s.ParentMode ? Visibility.Visible : Visibility.Collapsed;
        EndNowButton.IsEnabled = canSend;
        // A parent said yes, or the code started it: the parent panel has done its job.
        if (s.ParentMode && ParentPanel.Visibility == Visibility.Visible) ShowPanel(MainPanel);
        // The version and Updates are for a parent only: they go when parent mode ends (docs/SPEC.md §12.11).
        var updates = _model.Updates;
        var showVersion = s.ParentMode && updates is not null;
        VersionLink.Visibility = showVersion ? Visibility.Visible : Visibility.Collapsed;
        if (updates is not null) VersionLink.Content = UpdateWords.VersionLabel(updates);
        if (!showVersion && UpdatesPanel.Visibility == Visibility.Visible) ShowPanel(MainPanel);
        RenderCard();
    }

    private void ShowPanel(FrameworkElement panel)
    {
        MainPanel.Visibility = panel == MainPanel ? Visibility.Visible : Visibility.Collapsed;
        AskPanel.Visibility = panel == AskPanel ? Visibility.Visible : Visibility.Collapsed;
        MessagePanel.Visibility = panel == MessagePanel ? Visibility.Visible : Visibility.Collapsed;
        ParentPanel.Visibility = panel == ParentPanel ? Visibility.Visible : Visibility.Collapsed;
        UpdatesPanel.Visibility = panel == UpdatesPanel ? Visibility.Visible : Visibility.Collapsed;
        if (AppWindow.IsVisible) Place();
    }

    // ---- Updates (docs/SPEC.md §12.11): the version, one status line, one main button. Opening it checks at once. ----

    private void OnVersion(object sender, RoutedEventArgs e) => OpenUpdates();

    private async void OpenUpdates()
    {
        ShowPanel(UpdatesPanel);
        RenderUpdates();
        if (_model.Updates is not { } view) return;
        long? seconds = _updateCheckEndedAt == 0 ? null : (Environment.TickCount64 - _updateCheckEndedAt) / 1000;
        if (UpdateWords.CheckOnOpen(view, seconds)) await CheckNowAsync();
    }

    private async Task CheckNowAsync()
    {
        if (_model.Sender is not { } send) return;
        // The service answers with update lines (checking, then the result); a service that cannot be reached is a failed check.
        if (!await Safely(send.CheckForUpdatesAsync) && _model.Updates is { } view)
        {
            _model.SetUpdates(view with { State = UpdateStates.CheckFailed });
        }
    }

    private async void OnUpdatesMain(object sender, RoutedEventArgs e)
    {
        if (_model.Updates is not { } view || _model.Sender is not { } send) return;
        if (UpdateWords.MainButtonUpdates(view))
        {
            if (!await Safely(send.UpdateNowAsync)) _model.SetUpdates(view with { State = UpdateStates.Failed });
        }
        else
        {
            await CheckNowAsync();
        }
    }

    private void RenderUpdates()
    {
        if (_model.Updates is not { } view) return;
        if (_updatesPrevious == UpdateStates.Checking && view.State != UpdateStates.Checking) _updateCheckEndedAt = Environment.TickCount64;
        _updatesPrevious = view.State;
        VersionLink.Content = UpdateWords.VersionLabel(view);
        UpdatesVersion.Text = $"Screen Time · {UpdateWords.VersionLabel(view)}";
        var status = UpdateWords.Status(view);
        UpdatesStatus.Text = status ?? "";
        if (view.State is UpdateStates.Failed or UpdateStates.CheckFailed) UpdatesStatus.Foreground = Brush("StCriticalBrush");
        else UpdatesStatus.ClearValue(TextBlock.ForegroundProperty);
        var label = UpdateWords.MainButton(view);
        var offers = UpdateWords.MainButtonUpdates(view);
        UpdatesMain.Visibility = label is null ? Visibility.Collapsed : Visibility.Visible;
        UpdatesMain.Content = label ?? "";
        UpdatesSpinner.IsActive = label is null;
        UpdatesSpinner.Visibility = label is null ? Visibility.Visible : Visibility.Collapsed;
        UpdatesNote.Text = UpdateWords.WhatWillHappen;
        UpdatesNote.Visibility = offers ? Visibility.Visible : Visibility.Collapsed;
        UpdatesLater.Visibility = offers ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnParent(object sender, RoutedEventArgs e) => OpenParent();

    // ---- I'm the parent: ask every parent at once; or the parent code; then how long. ----

    private async void OpenParent()
    {
        ParentTitle.Text = "Hand to a parent";
        ParentWaitPart.Visibility = Visibility.Visible;
        ParentCodePart.Visibility = Visibility.Collapsed;
        ParentDurationPart.Visibility = Visibility.Collapsed;
        ParentSpinner.IsActive = true;
        ParentSpinner.Visibility = Visibility.Visible;
        var parents = _model.Status?.ParentsAnd ?? "your parents";
        ParentWaitText.Text = $"Asking {parents}…";
        ShowPanel(ParentPanel);
        if (_model.Sender is not { } send) return;
        var asked = await Safely(send.RequestParentModeAsync);
        if (ParentPanel.Visibility != Visibility.Visible || ParentWaitPart.Visibility != Visibility.Visible) return;
        if (asked == SendResult.Offline)
        {
            ParentSpinner.IsActive = false;
            ParentSpinner.Visibility = Visibility.Collapsed;
            ParentWaitText.Text = $"Can't reach {parents} right now. A parent can use the parent code.";
            return;
        }
        ParentWaitText.Text = $"We've asked {parents} to approve.";
    }

    private void ShowParentNo(string text)
    {
        if (ParentPanel.Visibility != Visibility.Visible || ParentWaitPart.Visibility != Visibility.Visible) return;
        ParentSpinner.IsActive = false;
        ParentSpinner.Visibility = Visibility.Collapsed;
        ParentWaitText.Text = text;
    }

    private void OnCodeInstead(object sender, RoutedEventArgs e)
    {
        ParentTitle.Text = "Parent code";
        ParentWaitPart.Visibility = Visibility.Collapsed;
        ParentCodePart.Visibility = Visibility.Visible;
        CodeBox.Text = "";
        CodeError.Visibility = Visibility.Collapsed;
        CodeCheck.Content = "Check";
        CodeBox.Focus(FocusState.Programmatic);
    }

    private void OnCodeChanged(object sender, TextChangedEventArgs e)
    {
        var digits = new string(CodeBox.Text.Where(char.IsAsciiDigit).ToArray());
        if (digits != CodeBox.Text)
        {
            CodeBox.Text = digits;
            CodeBox.SelectionStart = digits.Length;
        }
        // The error stays until the kid types again (clearing the box after a wrong code also lands here, later).
        if (digits.Length > 0) CodeError.Visibility = Visibility.Collapsed;
        CodeCheck.IsEnabled = digits.Length == 6;
    }

    private async void OnCodeCheck(object sender, RoutedEventArgs e)
    {
        if (_model.Sender is not { } send) return;
        CodeCheck.IsEnabled = false;
        CodeCheck.Content = "Checking…";
        var right = await Safely(() => send.CheckParentCodeAsync(CodeBox.Text));
        CodeCheck.Content = "Check";
        if (!right)
        {
            CodeBox.Text = "";
            CodeError.Visibility = Visibility.Visible;
            return;
        }
        ParentTitle.Text = "How long?";
        ParentCodePart.Visibility = Visibility.Collapsed;
        ParentDurationPart.Visibility = Visibility.Visible;
    }

    private async void OnDuration(object sender, RoutedEventArgs e)
    {
        if (_model.Sender is not { } send) return;
        var tag = (string)((Button)sender).Tag;
        int? minutes = tag.Length == 0 ? null : int.Parse(tag, System.Globalization.CultureInfo.InvariantCulture);
        ParentDurationPart.IsHitTestVisible = false;
        var started = await Safely(() => send.StartParentModeAsync(minutes));
        ParentDurationPart.IsHitTestVisible = true;
        // Started: the next view says parent mode is on and Render closes this panel. Not started (the code got too
        // old): back to the code.
        if (!started) OnCodeInstead(sender, e);
    }

    private async void OnEndNow(object sender, RoutedEventArgs e)
    {
        if (_model.Sender is not { } send) return;
        EndNowButton.IsEnabled = false;
        await Safely(send.EndParentModeAsync);
        EndNowButton.IsEnabled = true;
    }

    private void OnBack(object sender, RoutedEventArgs e) => ShowPanel(MainPanel);

    private void OnAsk(object sender, RoutedEventArgs e) => OpenAsk();

    private void OnMessage(object sender, RoutedEventArgs e) => OpenMessage();

    // ---- Ask for more time: 15 min, 30 min or 1 hour (15 chosen), an optional reason, Send. ----

    private void OpenAsk()
    {
        _askMinutes = 15;
        foreach (var chip in new[] { Chip15, Chip30, Chip60 }) chip.IsChecked = chip == Chip15;
        ReasonBox.Text = "";
        AskError.Visibility = Visibility.Collapsed;
        AskSend.IsEnabled = true;
        AskSend.Content = "Send";
        ShowPanel(AskPanel);
    }

    private void OnChip(object sender, RoutedEventArgs e)
    {
        var picked = (ToggleButton)sender;
        foreach (var chip in new[] { Chip15, Chip30, Chip60 }) chip.IsChecked = chip == picked;
        _askMinutes = int.Parse((string)picked.Tag, System.Globalization.CultureInfo.InvariantCulture);
    }

    private void OnReasonChanged(object sender, TextChangedEventArgs e) => ReasonCount.Text = $"{ReasonBox.Text.Length}/{MaxChars}";

    private async void OnAskSend(object sender, RoutedEventArgs e)
    {
        if (_model.Sender is not { } send) return;
        AskSend.IsEnabled = false;
        AskSend.Content = "Sending…";
        AskError.Visibility = Visibility.Collapsed;
        var reason = ReasonBox.Text.Trim();
        var result = await Safely(() => send.AskAsync(_askMinutes, reason.Length == 0 ? null : reason));
        if (result is SendResult.Sent or SendResult.AlreadyAsked)
        {
            ShowPanel(MainPanel);
            return;
        }
        AskError.Text = CantReach();
        AskError.Visibility = Visibility.Visible;
        AskSend.Content = "Send";
        AskSend.IsEnabled = true;
    }

    // ---- Messages both ways (docs/SPEC.md §12.13, K5): the card on the main panel, and the Messages panel. ----

    private static readonly string[] AvatarHex = ["#0F766E", "#7C3AED", "#DB2777", "#2563EB", "#EA580C", "#16A34A", "#CA8A04", "#475569"];

    private TrayMessage? _card;

    private void RenderMessages()
    {
        if (_model.Status is not null) MessageButton.Content = TrayMessageText.ButtonText(TrayMessageText.UnreadCount(_model.Messages));
        RenderCard();
        if (MessagePanel.Visibility == Visibility.Visible) RenderConversation();
    }

    /// <summary>The newest message from Mum or Dad on the main panel; on screen counts as read.</summary>
    private void RenderCard()
    {
        var wasVisible = MessageCard.Visibility == Visibility.Visible;
        var m = _model.Status is { ParentMode: false } ? TrayMessageText.CardMessage(_model.Messages, _model.ClosedCards) : null;
        if (m is null)
        {
            _card = null;
            MessageCard.Visibility = Visibility.Collapsed;
        }
        else
        {
            var changed = _card?.Id != m.Id || _card?.Answer != m.Answer;
            _card = m;
            var parents = _model.Status?.ParentNames ?? [];
            CardAvatar.Fill = HexBrush(AvatarHex[TrayMessageText.ParentColorIndex(m.ByName, parents)]);
            CardInitial.Text = (m.ByName ?? "?")[..1].ToUpperInvariant();
            var open = m.Question && m.Answer is null;
            CardWhen.Text = open ? TrayMessageText.AskingLabel(m.ByName) : TrayMessageText.CardWhen(m, DateTimeOffset.UtcNow, TimeZoneInfo.Local);
            CardBody.Text = m.Body;
            CardAnswerRow.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
            CardOkRow.Visibility = open ? Visibility.Collapsed : Visibility.Visible;
            if (changed)
            {
                CardReplyBox.Text = "";
                CardError.Visibility = Visibility.Collapsed;
            }
            MessageCard.Visibility = Visibility.Visible;
            if (m.ReadAt is null && IsOpen) _model.MarkRead([m.Id]);
        }
        if (wasVisible != (MessageCard.Visibility == Visibility.Visible) && IsOpen) Place();
    }

    private void OnCardClose(object sender, RoutedEventArgs e)
    {
        if (_card is null) return;
        _model.ClosedCards.Add(_card.Id);
        RenderCard();
    }

    private void OnCardReplyChanged(object sender, TextChangedEventArgs e) =>
        CardSend.IsEnabled = !_sending && CardReplyBox.Text.Trim().Length > 0;

    private void OnCardReplyKey(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        OnCardSend(sender, e);
    }

    private async void OnCardSend(object sender, RoutedEventArgs e) => await SendFromCard(CardReplyBox.Text.Trim());

    private async void OnCardOk(object sender, RoutedEventArgs e) => await SendFromCard(TrayMessageText.OkThanks);

    private async Task SendFromCard(string text)
    {
        if (_card is not { } card || text.Length == 0 || _sending || _model.Sender is not { } send) return;
        _sending = true;
        CardSend.IsEnabled = false;
        CardOk.IsEnabled = false;
        CardError.Visibility = Visibility.Collapsed;
        var id = Guid.NewGuid().ToString();
        var result = await Safely(() => send.MessageAsync(null, text));
        _sending = false;
        CardOk.IsEnabled = true;
        if (result is SendResult.Offline)
        {
            CardError.Text = CantReach();
            CardError.Visibility = Visibility.Visible;
            CardSend.IsEnabled = CardReplyBox.Text.Trim().Length > 0;
            return;
        }
        _model.ClosedCards.Add(card.Id);
        _model.AddOwn(id, text);
    }

    private async void OnCardAnswer(object sender, RoutedEventArgs e)
    {
        if (_card is not { } card) return;
        var result = await _model.AnswerAsync(card.Id, (string)((FrameworkElement)sender).Tag == "yes");
        if (result is SendResult.Offline)
        {
            CardError.Text = CantReach();
            CardError.Visibility = Visibility.Visible;
        }
    }

    /// <summary>Messages: the whole conversation; everything on it is read, and the card goes.</summary>
    private void OpenMessage()
    {
        var s = _model.Status;
        MessageTitle.Text = s?.ParentsAnd ?? "Mum and Dad";
        PresetList.Children.Clear();
        foreach (var preset in s?.Presets ?? [])
        {
            var chip = new Button
            {
                Content = preset.Text,
                CornerRadius = new CornerRadius(16),
                Padding = new Thickness(12, 5, 12, 5),
                Tag = preset,
            };
            chip.Click += OnPreset;
            PresetList.Children.Add(chip);
        }
        OwnBox.Text = "";
        MessageError.Visibility = Visibility.Collapsed;
        MessageSend.IsEnabled = false;
        foreach (var m in _model.Messages.Where(m => m.FromParent)) _model.ClosedCards.Add(m.Id);
        ShowPanel(MessagePanel);
        _model.MarkRead([.. _model.Messages.Where(m => m.FromParent && m.ReadAt is null).Select(m => m.Id)]);
        RenderConversation();
    }

    private void RenderConversation()
    {
        ConversationList.Children.Clear();
        var parents = _model.Status?.ParentNames ?? [];
        foreach (var m in _model.Messages) ConversationList.Children.Add(Bubble(m, parents));
        if (_model.Messages.Count == 0)
        {
            ConversationList.Children.Add(new TextBlock
            {
                Text = $"No messages yet. Write to {_model.Status?.ParentsAnd ?? "Mum and Dad"} below.",
                TextWrapping = TextWrapping.Wrap,
                Foreground = Brush("StMutedBrush"),
            });
        }
        ConversationScroll.UpdateLayout();
        ConversationScroll.ChangeView(null, ConversationScroll.ScrollableHeight, null, true);
    }

    /// <summary>The kid's own words on the right in the accent colour; a parent's on the left with their initial.</summary>
    private FrameworkElement Bubble(TrayMessage m, IReadOnlyList<string> parents)
    {
        var stack = new StackPanel { Spacing = 2, HorizontalAlignment = m.FromParent ? HorizontalAlignment.Left : HorizontalAlignment.Right, MaxWidth = 280 };
        var inner = new StackPanel { Spacing = 6 };
        if (m.Question)
        {
            inner.Children.Add(new TextBlock { Text = TrayMessageText.AskingLabel(m.ByName), FontSize = 11, FontWeight = Microsoft.UI.Text.FontWeights.Bold, Foreground = Brush("StPlentyBrush") });
        }
        inner.Children.Add(new TextBlock
        {
            Text = m.Body,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 14,
            Foreground = m.FromParent ? Brush("StOnSurfaceBrush") : (Brush)Application.Current.Resources["TextOnAccentFillColorPrimaryBrush"],
        });
        if (m.Question && m.Answer is null)
        {
            var row = new Grid { ColumnSpacing = 6 };
            row.ColumnDefinitions.Add(new ColumnDefinition());
            row.ColumnDefinitions.Add(new ColumnDefinition());
            var yes = new Button { Content = "Yes", Tag = m.Id, HorizontalAlignment = HorizontalAlignment.Stretch, Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
            var no = new Button { Content = "No", Tag = m.Id, HorizontalAlignment = HorizontalAlignment.Stretch };
            Grid.SetColumn(no, 1);
            yes.Click += async (_, _) => await _model.AnswerAsync(m.Id, true);
            no.Click += async (_, _) => await _model.AnswerAsync(m.Id, false);
            row.Children.Add(yes);
            row.Children.Add(no);
            inner.Children.Add(row);
        }
        if (TrayMessageText.AnsweredLine(m) is { } answered)
        {
            inner.Children.Add(new TextBlock { Text = answered, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = Brush("StMutedBrush") });
        }
        var bubble = new Border
        {
            Child = inner,
            Padding = new Thickness(12, 8, 12, 8),
            CornerRadius = m.FromParent ? new CornerRadius(14, 14, 14, 4) : new CornerRadius(14, 14, 4, 14),
            Background = m.FromParent ? Brush("StSurfaceVariantBrush") : (Brush)Application.Current.Resources["AccentFillColorDefaultBrush"],
        };
        if (m.FromParent)
        {
            var row = new Grid { ColumnSpacing = 8 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition());
            var avatar = new Grid { Width = 26, Height = 26, VerticalAlignment = VerticalAlignment.Bottom };
            avatar.Children.Add(new Microsoft.UI.Xaml.Shapes.Ellipse { Fill = HexBrush(AvatarHex[TrayMessageText.ParentColorIndex(m.ByName, parents)]) });
            avatar.Children.Add(new TextBlock { Text = (m.ByName ?? "?")[..1].ToUpperInvariant(), Foreground = new SolidColorBrush(Microsoft.UI.Colors.White), FontSize = 11, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center });
            Grid.SetColumn(bubble, 1);
            row.Children.Add(avatar);
            row.Children.Add(bubble);
            stack.Children.Add(row);
        }
        else
        {
            stack.Children.Add(bubble);
        }
        stack.Children.Add(new TextBlock
        {
            Text = TrayMessageText.MetaLine(m, TimeZoneInfo.Local),
            FontSize = 11,
            Foreground = Brush("StMutedBrush"),
            HorizontalAlignment = m.FromParent ? HorizontalAlignment.Left : HorizontalAlignment.Right,
            Margin = m.FromParent ? new Thickness(34, 0, 0, 0) : new Thickness(0),
        });
        return stack;
    }

    /// <summary>A preset sends at once.</summary>
    private async void OnPreset(object sender, RoutedEventArgs e)
    {
        var preset = (TrayPreset)((FrameworkElement)sender).Tag;
        await SendOwn(Guid.NewGuid().ToString(), preset.Id, preset.Text);
    }

    private void OnOwnChanged(object sender, TextChangedEventArgs e)
    {
        OwnCount.Text = $"{OwnBox.Text.Length}/{MaxChars}";
        // A new id when the words change; the same one for a retry.
        _ownId = Guid.NewGuid().ToString();
        MessageSend.IsEnabled = !_sending && OwnBox.Text.Trim().Length > 0;
    }

    private void OnOwnKey(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        OnMessageSend(sender, e);
    }

    private async void OnMessageSend(object sender, RoutedEventArgs e)
    {
        var text = OwnBox.Text.Trim();
        if (text.Length == 0) return;
        if (await SendOwn(_ownId, null, text)) OwnBox.Text = "";
    }

    private async Task<bool> SendOwn(string id, string? presetId, string text)
    {
        if (_sending || _model.Sender is not { } send) return false;
        _sending = true;
        MessageSend.IsEnabled = false;
        MessageError.Visibility = Visibility.Collapsed;
        var result = await Safely(() => send.MessageAsync(presetId, text));
        _sending = false;
        if (result is SendResult.Offline)
        {
            MessageError.Text = CantReach();
            MessageError.Visibility = Visibility.Visible;
            MessageSend.IsEnabled = OwnBox.Text.Trim().Length > 0;
            return false;
        }
        _model.AddOwn(id, text);
        return true;
    }

    private static SolidColorBrush HexBrush(string hex) => new(Windows.UI.Color.FromArgb(
        255,
        Convert.ToByte(hex[1..3], 16),
        Convert.ToByte(hex[3..5], 16),
        Convert.ToByte(hex[5..7], 16)));

    // ---- Answers ----

    private void ShowAnswer(string text, bool approved) =>
        ShowCard(text, approved ? "StPlentyBrush" : "StSurfaceVariantBrush", approved ? "StOnPrimaryBrush" : "StOnSurfaceBrush", 4);

    /// <summary>The caught card (docs/SPEC.md §14): orange, on the main panel, for 8 s.</summary>
    private void ShowCaught(string text)
    {
        ShowPanel(MainPanel);
        ShowCard(text, "StCriticalBrush", "StOnCriticalBrush", 8);
    }

    private void ShowCard(string text, string background, string foreground, int seconds)
    {
        AnswerText.Text = text;
        AnswerCard.Background = Brush(background);
        AnswerText.Foreground = Brush(foreground);
        AnswerCard.Visibility = Visibility.Visible;
        _answerTimer.Stop();
        _answerTimer.Interval = TimeSpan.FromSeconds(seconds);
        _answerTimer.Start();
    }

    private string CantReach() => $"Can't reach {_model.Status?.ParentsOr ?? "your parents"} right now. Check the internet and try again.";

    /// <summary>A send that throws counts as offline: the kid just taps Send again.</summary>
    private static async Task<SendResult> Safely(Func<Task<SendResult>> send)
    {
        try
        {
            return await send();
        }
        catch (Exception e)
        {
            TrayLog.Write($"send: {e.Message}");
            return SendResult.Offline;
        }
    }

    /// <summary>A yes-or-no call that throws counts as no.</summary>
    private static async Task<bool> Safely(Func<Task<bool>> send)
    {
        try
        {
            return await send();
        }
        catch (Exception e)
        {
            TrayLog.Write($"send: {e.Message}");
            return false;
        }
    }

    private static string LevelBrushKey(TrayLevel level) => level switch
    {
        TrayLevel.Plenty => "StPlentyBrush",
        TrayLevel.Low => "StLowBrush",
        TrayLevel.Critical or TrayLevel.Locked => "StCriticalBrush",
        _ => "StMutedBrush",
    };

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    [LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(nint hwnd);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool SetForegroundWindow(nint hwnd);
}
