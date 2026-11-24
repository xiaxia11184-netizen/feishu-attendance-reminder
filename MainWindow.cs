using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace AttendanceReminder
{
    internal sealed class MainWindow : Form
    {
        private readonly DataStore store;
        private readonly List<AttendanceRecord> records;
        private readonly Label status = new Label { AutoSize = true };
        private readonly Label lastEvent = new Label { Dock = DockStyle.Fill, AutoEllipsis = true, TextAlign = ContentAlignment.MiddleLeft };
        private readonly TabControl tabs = new TabControl { Dock = DockStyle.Fill };
        private readonly TabPage pushPage = new TabPage("手机提醒");
        private readonly DateTimePicker firstDay = DateField(false);
        private readonly DateTimePicker lastDay = DateField(false);
        private readonly Label total = new Label { AutoSize = true };
        private readonly NumericUpDown goal = new NumericUpDown { Minimum = 0, Maximum = 10000, DecimalPlaces = 2, Width = 84 };
        private readonly DataGridView grid = new DataGridView
        {
            Dock = DockStyle.Fill, ReadOnly = true, MultiSelect = false, RowHeadersVisible = false,
            AllowUserToAddRows = false, AllowUserToDeleteRows = false,
            AutoSizeColumnsMode = DataGridViewAutoSizeColumnsMode.Fill,
            SelectionMode = DataGridViewSelectionMode.FullRowSelect, BackgroundColor = SystemColors.Window,
            RowTemplate = { Height = 28 }
        };
        private decimal goalHours;
        private DateTime lastToday = DateTime.Today;

        public MainWindow(DataStore store, PushSettings push, decimal initialGoal, bool useClock, Action<PushSettings> savePush,
            Action<decimal> saveGoal, Action<bool> saveClock, Func<PushSettings, Task<string>> testPush)
        {
            this.store = store;
            records = store.LoadRecords();
            goalHours = initialGoal;
            Text = Program.AppName;
            Font = new Font("Microsoft YaHei UI", 10);
            ClientSize = new Size(770, 520);
            MinimumSize = new Size(715, 500);
            StartPosition = FormStartPosition.CenterScreen;
            Icon = SystemIcons.Information;

            var outer = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 4, Padding = new Padding(14) };
            outer.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            outer.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            outer.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            outer.RowStyles.Add(new RowStyle(SizeType.Absolute, 33));
            outer.Controls.Add(new Label { Text = Program.AppName, AutoSize = true, Font = new Font(Font.FontFamily, 16, FontStyle.Bold) });
            status.Margin = new Padding(3, 4, 3, 10);
            outer.Controls.Add(status);
            outer.Controls.Add(tabs);
            outer.Controls.Add(lastEvent);
            Controls.Add(outer);

            tabs.TabPages.Add(BuildRecords(saveGoal));
            BuildPushSettings(push, useClock, savePush, saveClock, testPush);
            tabs.TabPages.Add(pushPage);
            if (!push.IsConfigured) ShowPushSettings();
            FormClosing += delegate(object sender, FormClosingEventArgs args)
            {
                if (args.CloseReason != CloseReason.UserClosing) return;
                args.Cancel = true;
                Hide();
            };
            VisibleChanged += delegate
            {
                if (!Visible || lastToday == DateTime.Today) return;
                if (firstDay.Value.Date == lastToday && lastDay.Value.Date == lastToday) SelectToday();
                lastToday = DateTime.Today;
            };
        }

        public void SetStatus(string text) { status.Text = text; }
        public void SetLastEvent(string text) { lastEvent.Text = text; }
        public void ShowPushSettings() { tabs.SelectedTab = pushPage; }

        private TabPage BuildRecords(Action<decimal> saveGoal)
        {
            var page = new TabPage("时长记录");
            var layout = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 5, ColumnCount = 1, Padding = new Padding(10) };
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));

            firstDay.AccessibleName = "统计开始日期";
            lastDay.AccessibleName = "统计结束日期";
            firstDay.ValueChanged += delegate { RefreshRecords(); };
            lastDay.ValueChanged += delegate { RefreshRecords(); };
            layout.Controls.Add(Row(Caption("从"), firstDay, Caption("到"), lastDay, Button("今天", SelectToday)));
            goal.Value = Math.Min(goal.Maximum, Math.Max(goal.Minimum, goalHours));
            goal.AccessibleName = "目标小时数";
            layout.Controls.Add(Row(Caption("时长目标（小时）"), goal, Button("保存目标", delegate
            {
                TryAction(delegate { saveGoal(goal.Value); goalHours = goal.Value; RefreshRecords(); });
            })));
            total.Margin = new Padding(3, 7, 3, 10);
            layout.Controls.Add(total);

            grid.Columns.Add("Start", "飞书签到时间");
            grid.Columns.Add("End", "飞书签退时间");
            grid.Columns.Add("Total", "此范围计入");
            grid.CellDoubleClick += delegate(object sender, DataGridViewCellEventArgs args)
            {
                if (args.RowIndex >= 0) EditRecord(SelectedRecord());
            };
            layout.Controls.Add(grid);
            layout.Controls.Add(Row(Button("录入一段", delegate { EditRecord(null); }),
                Button("修改选中", delegate { var selected = SelectedRecord(); if (selected != null) EditRecord(selected); }),
                Button("删除选中", DeleteSelected)));
            page.Controls.Add(layout);
            SelectToday();
            return page;
        }

        private void SelectToday()
        {
            firstDay.Value = lastDay.Value = DateTime.Today;
            RefreshRecords();
        }

        private void RefreshRecords()
        {
            grid.Rows.Clear();
            if (firstDay.Value.Date > lastDay.Value.Date)
            {
                total.Text = "结束日期应不早于开始日期。";
                return;
            }

            TimeSpan result = TimeSpan.Zero;
            foreach (var record in records.OrderBy(item => item.StartTicks))
            {
                TimeSpan duration = AttendanceRecords.InRange(record, firstDay.Value, lastDay.Value);
                if (duration == TimeSpan.Zero) continue;
                result += duration;
                int row = grid.Rows.Add(record.Start().ToString("yyyy-MM-dd HH:mm:ss"),
                    record.End().ToString("yyyy-MM-dd HH:mm:ss"), AttendanceRecords.Format(duration));
                grid.Rows[row].Tag = record;
            }
            total.Text = "合计  " + AttendanceRecords.Format(result);
            if (goalHours == 0) return;
            var remaining = TimeSpan.FromHours((double)goalHours) - result;
            total.Text += remaining > TimeSpan.Zero ? "    还差  " + AttendanceRecords.Format(remaining) : "    已达目标";
        }

        private AttendanceRecord SelectedRecord()
        {
            return grid.SelectedRows.Count == 0 ? null : grid.SelectedRows[0].Tag as AttendanceRecord;
        }

        private void EditRecord(AttendanceRecord existing)
        {
            using (var dialog = new Form
            {
                Text = existing == null ? "录入一段打卡" : "修改打卡时间", Font = Font,
                StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog,
                MinimizeBox = false, MaximizeBox = false, ShowInTaskbar = false, ClientSize = new Size(430, 153)
            })
            {
                var start = DateField(true);
                var end = DateField(true);
                start.AccessibleName = "飞书签到时间";
                end.AccessibleName = "飞书签退时间";
                var day = firstDay.Value.Date == lastDay.Value.Date ? firstDay.Value.Date : DateTime.Today;
                start.Value = existing == null ? day : existing.Start();
                end.Value = existing == null ? day : existing.End();
                var save = Button("保存", delegate
                {
                    if (end.Value <= start.Value)
                    {
                        MessageBox.Show(dialog, "签退时间应晚于签到时间。", Program.AppName);
                        return;
                    }
                    var candidate = new AttendanceRecord
                    {
                        Id = existing == null ? Guid.NewGuid().ToString("N") : existing.Id,
                        StartTicks = start.Value.Ticks, EndTicks = end.Value.Ticks
                    };
                    if (AttendanceRecords.Overlaps(records, candidate))
                    {
                        MessageBox.Show(dialog, "这段时间与已有记录重叠，请核对飞书时间。", Program.AppName);
                        return;
                    }
                    var next = records.Where(item => item.Id != candidate.Id).ToList();
                    next.Add(candidate);
                    try { ReplaceRecords(next); dialog.DialogResult = DialogResult.OK; }
                    catch (Exception error) { MessageBox.Show(dialog, error.Message, Program.AppName); }
                });
                var cancel = new Button { Text = "取消", AutoSize = true, DialogResult = DialogResult.Cancel };
                var layout = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, Padding = new Padding(10), WrapContents = false };
                layout.Controls.Add(Row(Caption("飞书签到时间"), start));
                layout.Controls.Add(Row(Caption("飞书签退时间"), end));
                layout.Controls.Add(Row(save, cancel));
                dialog.Controls.Add(layout);
                dialog.AcceptButton = save;
                dialog.CancelButton = cancel;
                dialog.ShowDialog(this);
            }
        }

        private void DeleteSelected()
        {
            var selected = SelectedRecord();
            if (selected == null) return;
            if (MessageBox.Show(this, "删除选中的本地打卡记录？", Program.AppName, MessageBoxButtons.YesNo,
                MessageBoxIcon.Question, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
            TryAction(delegate { ReplaceRecords(records.Where(item => item.Id != selected.Id).ToList()); });
        }

        private void ReplaceRecords(List<AttendanceRecord> next)
        {
            store.SaveRecords(next);
            records.Clear();
            records.AddRange(next);
            RefreshRecords();
        }

        private void BuildPushSettings(PushSettings push, bool useClock, Action<PushSettings> savePush, Action<bool> saveClock,
            Func<PushSettings, Task<string>> testPush)
        {
            var fields = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 9, Padding = new Padding(10), AutoScroll = true };
            fields.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            fields.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            for (int i = 0; i < fields.RowCount; i++) fields.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            string topic = push.IsConfigured ? push.Topic : PushSettings.NewTopic();
            var topicBox = Input(topic, "ntfy 订阅主题", true, 64);
            topicBox.ReadOnly = true;
            var link = Input(push.AttendanceLink, "飞书假勤链接", false, 512);
            fields.Controls.Add(Caption("ntfy 订阅主题"), 0, 0);
            fields.Controls.Add(topicBox, 1, 0);
            fields.Controls.Add(Row(Button("复制主题名", delegate { TryAction(delegate { Clipboard.SetText(topic); }); }),
                Button("复制手机订阅链接", delegate { TryAction(delegate { Clipboard.SetText(PushSettings.SubscribeLink(topic)); }); }),
                LaunchLink("安装 ntfy", "https://play.google.com/store/apps/details?id=io.heckel.ntfy")), 1, 1);
            fields.Controls.Add(Caption("假勤链接（可选）"), 0, 2);
            fields.Controls.Add(link, 1, 2);

            Func<PushSettings> draft = delegate
            {
                string url = link.Text.Trim();
                Uri parsed;
                if (url.Length > 0 && (!Uri.TryCreate(url, UriKind.Absolute, out parsed) ||
                    parsed.Scheme != Uri.UriSchemeHttps || parsed.Host != "applink.feishu.cn" ||
                    !String.IsNullOrEmpty(parsed.UserInfo) || !parsed.IsDefaultPort))
                    throw new ArgumentException("请输入手机上验证过的 https://applink.feishu.cn 假勤链接，或留空。");
                return new PushSettings { Topic = topic, AttendanceLink = url };
            };
            var startup = new CheckBox { AutoSize = true, Text = "开机登录后启动并提醒签到", Checked = StartupRegistration.IsEnabled(), Margin = new Padding(3, 9, 3, 7) };
            bool undo = false;
            startup.CheckedChanged += delegate
            {
                if (undo) return;
                try { StartupRegistration.SetEnabled(startup.Checked); }
                catch (Exception error)
                {
                    undo = true;
                    startup.Checked = !startup.Checked;
                    undo = false;
                    MessageBox.Show(this, error.Message, Program.AppName);
                }
            };
            fields.Controls.Add(startup, 1, 3);
            var test = new Button { Text = useClock ? "测试手机倒计时" : "发送测试通知", AutoSize = true };
            var feedback = new Label { AutoSize = true, MaximumSize = new Size(460, 0), Margin = new Padding(3, 5, 3, 12) };
            test.Click += async delegate
            {
                test.Enabled = false;
                try
                {
                    var current = draft();
                    feedback.Text = "正在发送测试通知…";
                    feedback.Text = await testPush(current);
                }
                catch (ArgumentException error) { feedback.Text = error.Message; }
                finally { if (!test.IsDisposed) test.Enabled = true; }
            };
            fields.Controls.Add(Row(Button("保存推送设置", delegate
            {
                TryAction(delegate { savePush(draft()); feedback.Text = "已保存。"; });
            }), test), 1, 4);
            fields.Controls.Add(feedback, 1, 5);
            var notes = new Label
            {
                Text = "在手机 ntfy 订阅同一主题后保存，再发送测试通知。请勿公开主题名或订阅链接。",
                AutoSize = true, MaximumSize = new Size(450, 0), Margin = new Padding(3, 9, 3, 5)
            };
            fields.Controls.Add(notes, 1, 6);
            fields.Controls.Add(Row(Button("打开诊断日志", delegate
            {
                TryAction(delegate
                {
                    if (File.Exists(store.LogPath)) Process.Start(new ProcessStartInfo("notepad.exe", "\"" + store.LogPath + "\""));
                    else MessageBox.Show(this, "还没有诊断日志。", Program.AppName);
                });
            })), 1, 7);
            var clock = new CheckBox { AutoSize = true, Text = "使用手机系统倒计时提醒", Checked = useClock };
            bool resetClock = false;
            clock.CheckedChanged += delegate
            {
                if (resetClock) return;
                try { saveClock(clock.Checked); test.Text = clock.Checked ? "测试手机倒计时" : "发送测试通知"; }
                catch (Exception error)
                {
                    resetClock = true;
                    clock.Checked = !clock.Checked;
                    resetClock = false;
                    MessageBox.Show(this, error.Message, Program.AppName);
                }
            };
            fields.Controls.Add(clock, 1, 8);
            pushPage.Controls.Add(fields);
        }

        private void TryAction(Action action)
        {
            try { action(); }
            catch (Exception error) { MessageBox.Show(this, error.Message, Program.AppName, MessageBoxButtons.OK, MessageBoxIcon.Error); }
        }

        private static TextBox Input(string value, string name, bool password, int maxLength)
        {
            return new TextBox { Text = value, AccessibleName = name, UseSystemPasswordChar = password, MaxLength = maxLength, Dock = DockStyle.Fill };
        }

        private static FlowLayoutPanel Row(params Control[] controls)
        {
            var row = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Dock = DockStyle.Fill, Margin = Padding.Empty };
            row.Controls.AddRange(controls);
            return row;
        }

        private static DateTimePicker DateField(bool time)
        {
            return new DateTimePicker { Format = DateTimePickerFormat.Custom, CustomFormat = time ? "yyyy-MM-dd HH:mm:ss" : "yyyy-MM-dd",
                Width = time ? 205 : 129, MinDate = new DateTime(1900, 1, 1), MaxDate = new DateTime(2099, 12, 31, 23, 59, 59) };
        }

        private static Label Caption(string text) { return new Label { Text = text, AutoSize = true, Margin = new Padding(3, 7, 6, 3) }; }

        private static Button Button(string text, Action action)
        {
            var button = new Button { Text = text, AutoSize = true, Padding = new Padding(5, 0, 5, 0) };
            button.Click += delegate { action(); };
            return button;
        }

        private LinkLabel LaunchLink(string text, string address)
        {
            var label = new LinkLabel { Text = text, AutoSize = true, Margin = new Padding(3, 7, 14, 4) };
            label.LinkClicked += delegate { TryAction(delegate { Process.Start(address); }); };
            return label;
        }
    }
}
