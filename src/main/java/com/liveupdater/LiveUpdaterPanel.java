package com.liveupdater;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;

/**
 * Side panel showing whether sync is working and what is waiting to be sent. No game overlay.
 */
class LiveUpdaterPanel extends PluginPanel
{
	private final Supplier<List<String>> heldXp;
	private final JLabel status = new JLabel("Off");
	private final JLabel detail = new JLabel(" ");
	private final JLabel lastSuccess = new JLabel("Last success: never");
	private final JLabel nextSend = new JLabel(" ");
	private final JLabel sent = new JLabel();
	private final JLabel duplicates = new JLabel();
	private final JLabel rejected = new JLabel();
	private final JLabel dropped = new JLabel();
	private final JLabel testResult = new JLabel(" ");
	private final JLabel waitingTitle = new JLabel();
	private final JPanel waitingList = new JPanel();
	private List<String> shownLines = Collections.emptyList();

	LiveUpdaterPanel(Consumer<Consumer<String>> testConnection, Runnable syncNow, Supplier<List<String>> heldXp)
	{
		this.heldXp = heldXp;
		setLayout(new BorderLayout());
		setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JPanel rows = new JPanel(new GridLayout(0, 1, 0, 4));
		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		JLabel title = new JLabel("Live Updater");
		title.setForeground(ColorScheme.BRAND_ORANGE);
		rows.add(title);
		rows.add(status);
		rows.add(detail);
		rows.add(lastSuccess);
		rows.add(nextSend);
		rows.add(sent);
		rows.add(duplicates);
		rows.add(rejected);
		rows.add(dropped);

		JButton sync = new JButton("Sync now");
		sync.setToolTipText("Send held XP and everything queued within 5 seconds of the last request");
		sync.addActionListener(e -> syncNow.run());
		rows.add(sync);

		JButton test = new JButton("Test connection");
		test.addActionListener(e ->
		{
			testResult.setText("Testing...");
			testConnection.accept(result -> SwingUtilities.invokeLater(() -> testResult.setText(result)));
		});
		rows.add(test);
		rows.add(testResult);

		JPanel waiting = new JPanel(new BorderLayout(0, 4));
		waiting.setBackground(ColorScheme.DARK_GRAY_COLOR);
		waiting.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
		waitingTitle.setForeground(ColorScheme.BRAND_ORANGE);
		waiting.add(waitingTitle, BorderLayout.NORTH);
		waitingList.setLayout(new BoxLayout(waitingList, BoxLayout.Y_AXIS));
		waitingList.setBackground(ColorScheme.DARK_GRAY_COLOR);
		waiting.add(waitingList, BorderLayout.CENTER);

		JPanel content = new JPanel(new BorderLayout());
		content.setBackground(ColorScheme.DARK_GRAY_COLOR);
		content.add(rows, BorderLayout.NORTH);
		content.add(waiting, BorderLayout.CENTER);
		add(content, BorderLayout.NORTH);
		update(new SyncStatus("Off", null, 0, 0, 0, 0, 0, 0, -1, Collections.emptyList()));
	}

	/**
	 * Must be called on the Swing thread.
	 */
	void update(SyncStatus s)
	{
		status.setText("Status: " + s.getStatusLine());
		detail.setText(s.getDetail() == null ? " " : s.getDetail());
		lastSuccess.setText("Last success: " + (s.getLastSuccessAt() == 0 ? "never"
			: DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(s.getLastSuccessAt()))));
		List<String> held = heldXp.get();
		nextSend.setText(s.getNextSendSeconds() == 0 ? "Next send: now"
			: s.getNextSendSeconds() > 0 ? "Next send: in " + s.getNextSendSeconds() + " s"
			: !held.isEmpty() ? "Next send: at 1,000 XP or 1 min"
			: "Next send: nothing queued");
		sent.setText("Events sent: " + s.getAccepted());
		duplicates.setText("Duplicates: " + s.getDuplicates());
		rejected.setText("Rejected: " + s.getRejected());
		dropped.setText("Dropped (buffer full): " + s.getDropped());

		waitingTitle.setText("Waiting to send (" + (s.getQueueDepth() + held.size()) + ")");
		List<String> lines = new ArrayList<>();
		for (String xp : held)
		{
			lines.add(xp + " (batching)");
		}
		lines.addAll(s.getQueued());
		int hidden = s.getQueueDepth() - s.getQueued().size();
		if (hidden > 0)
		{
			lines.add("and " + hidden + " more");
		}
		if (lines.isEmpty())
		{
			lines.add("Nothing waiting");
		}
		if (!lines.equals(shownLines))
		{
			shownLines = lines;
			waitingList.removeAll();
			for (String line : lines)
			{
				waitingList.add(new JLabel(line));
			}
			waitingList.revalidate();
			waitingList.repaint();
		}
	}
}
