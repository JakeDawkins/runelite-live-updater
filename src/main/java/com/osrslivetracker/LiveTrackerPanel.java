package com.osrslivetracker;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.text.DateFormat;
import java.util.Date;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;

/**
 * Side panel showing whether sync is working. No game overlay.
 */
class LiveTrackerPanel extends PluginPanel
{
	private final JLabel status = new JLabel("Off");
	private final JLabel detail = new JLabel(" ");
	private final JLabel lastSuccess = new JLabel("Last success: never");
	private final JLabel sent = new JLabel();
	private final JLabel duplicates = new JLabel();
	private final JLabel rejected = new JLabel();
	private final JLabel dropped = new JLabel();
	private final JLabel queue = new JLabel();
	private final JLabel testResult = new JLabel(" ");

	LiveTrackerPanel(Consumer<Consumer<String>> testConnection)
	{
		setLayout(new BorderLayout());
		setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JPanel rows = new JPanel(new GridLayout(0, 1, 0, 4));
		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		JLabel title = new JLabel("OSRS Live Tracker");
		title.setForeground(ColorScheme.BRAND_ORANGE);
		rows.add(title);
		rows.add(status);
		rows.add(detail);
		rows.add(lastSuccess);
		rows.add(sent);
		rows.add(duplicates);
		rows.add(rejected);
		rows.add(dropped);
		rows.add(queue);

		JButton test = new JButton("Test connection");
		test.addActionListener(e ->
		{
			testResult.setText("Testing...");
			testConnection.accept(result -> SwingUtilities.invokeLater(() -> testResult.setText(result)));
		});
		rows.add(test);
		rows.add(testResult);

		add(rows, BorderLayout.NORTH);
		update(new SyncStatus("Off", null, 0, 0, 0, 0, 0, 0));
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
		sent.setText("Events sent: " + s.getAccepted());
		duplicates.setText("Duplicates: " + s.getDuplicates());
		rejected.setText("Rejected: " + s.getRejected());
		dropped.setText("Dropped (buffer full): " + s.getDropped());
		queue.setText("Queue depth: " + s.getQueueDepth());
	}
}
