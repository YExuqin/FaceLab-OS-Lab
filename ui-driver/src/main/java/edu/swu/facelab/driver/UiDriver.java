package edu.swu.facelab.driver;

import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Xml;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.xmlpull.v1.XmlSerializer;

/** Separate instrumentation package: observes FaceLab without restarting its process. */
public final class UiDriver extends Instrumentation {
  private Bundle args;

  @Override
  public void onCreate(Bundle arguments) {
    args = arguments;
    start();
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    try {
      AccessibilityNodeInfo root = null;
      for (int i = 0; i < 20 && root == null; i++) {
        root = getUiAutomation().getRootInActiveWindow();
        if (root == null) SystemClock.sleep(100);
      }
      if (root == null) throw new IllegalStateException("No active window");
      String op = args.getString("op", "dump");
      if (!op.equals("dump")) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes);
        AccessibilityNodeInfo selected = null;
        if (op.equals("text")) {
          int index = Integer.parseInt(args.getString("index", "0"));
          for (AccessibilityNodeInfo n : nodes)
            if (n.isEditable() && index-- == 0) {
              selected = n;
              break;
            }
        } else if (op.equals("scroll")) {
          for (AccessibilityNodeInfo n : nodes)
            if (n.isScrollable()) {
              selected = n;
              break;
            }
        } else {
          String value = args.getString("value", "");
          // Prefer explicit descriptions on controls over a same-named form label.
          for (AccessibilityNodeInfo n : nodes) {
            if (value.contentEquals(
                    n.getContentDescription() == null ? "" : n.getContentDescription())
                && n.isClickable()) {
              selected = n;
              break;
            }
          }
          for (AccessibilityNodeInfo n : nodes) {
            if (selected != null) break;
            if (value.contentEquals(n.getText() == null ? "" : n.getText())
                || value.contentEquals(
                    n.getContentDescription() == null ? "" : n.getContentDescription())) {
              AccessibilityNodeInfo candidate = n;
              while (!candidate.isClickable() && candidate.getParent() != null)
                candidate = candidate.getParent();
              if (candidate.isClickable()) {
                selected = candidate;
                break;
              }
            }
          }
        }
        if (selected == null)
          throw new IllegalArgumentException("Node not found: " + args.getString("value"));
        boolean ok;
        if (op.equals("text")) {
          Bundle text = new Bundle();
          text.putCharSequence(
              AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, args.getString("value"));
          ok = selected.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text);
        } else if (op.equals("scroll")) {
          ok =
              selected.performAction(
                  args.getString("value", "down").equals("up")
                      ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                      : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        } else if (op.equals("click")) {
          while (!selected.isClickable() && selected.getParent() != null)
            selected = selected.getParent();
          ok = selected.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } else throw new IllegalArgumentException("Unsupported operation");
        if (!ok) throw new IllegalStateException("Action rejected");
        SystemClock.sleep(200);
        root = getUiAutomation().getRootInActiveWindow();
      }
      StringWriter writer = new StringWriter();
      XmlSerializer xml = Xml.newSerializer();
      xml.setOutput(writer);
      xml.startDocument("UTF-8", true);
      xml.startTag(null, "hierarchy");
      if (root != null) dump(root, xml);
      xml.endTag(null, "hierarchy");
      xml.endDocument();
      result.putString("xml", writer.toString());
      result.putString("check", "PASS");
      finish(0, result);
    } catch (Exception e) {
      result.putString("error", e.toString());
      finish(1, result);
    }
  }

  private void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> nodes) {
    nodes.add(n);
    for (int i = 0; i < n.getChildCount(); i++) {
      AccessibilityNodeInfo child = n.getChild(i);
      if (child != null) collect(child, nodes);
    }
  }

  private void dump(AccessibilityNodeInfo n, XmlSerializer xml) throws Exception {
    xml.startTag(null, "node");
    xml.attribute(null, "text", n.getText() == null ? "" : n.getText().toString());
    xml.attribute(null, "class", String.valueOf(n.getClassName()));
    xml.attribute(
        null,
        "content-desc",
        n.getContentDescription() == null ? "" : n.getContentDescription().toString());
    xml.attribute(null, "checked", String.valueOf(n.isChecked()));
    xml.attribute(null, "enabled", String.valueOf(n.isEnabled()));
    Rect r = new Rect();
    n.getBoundsInScreen(r);
    xml.attribute(null, "bounds", r.toShortString());
    for (int i = 0; i < n.getChildCount(); i++) {
      AccessibilityNodeInfo child = n.getChild(i);
      if (child != null) dump(child, xml);
    }
    xml.endTag(null, "node");
  }
}
