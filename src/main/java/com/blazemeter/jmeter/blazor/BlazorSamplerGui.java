package com.blazemeter.jmeter.blazor;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.apache.jmeter.samplers.gui.AbstractSamplerGui;
import org.apache.jmeter.testelement.TestElement;

/**
 * GUI for {@link BlazorSampler}. Type actions surface the editable value first
 * so scripts stay parametrizable ({@code ${var}} / CSV) without digging through
 * raw hub JSON.
 */
public class BlazorSamplerGui extends AbstractSamplerGui {

    private static final long serialVersionUID = 1L;

    private final JTextField serverUrl = new JTextField(40);
    private final JTextField connection = new JTextField(20);
    private final JComboBox<String> action = new JComboBox<>(new String[] {
            BlazorSampler.CONNECT, BlazorSampler.NAVIGATE, BlazorSampler.INVOKE,
            BlazorSampler.TYPE, BlazorSampler.DISCONNECT
    });
    private final JTextField location = new JTextField(40);
    private final JTextField target = new JTextField(30);
    private final JTextArea arguments = new JTextArea(8, 40);
    private final JTextField timeout = new JTextField(8);
    private final JTextField inputValue = new JTextField(40);
    private final JTextField eventHandlerId = new JTextField(12);
    private final JTextField componentId = new JTextField(12);
    private final JTextField eventTypes = new JTextField(20);
    private final JLabel typeHint = new JLabel();
    private final JPanel actionCards = new JPanel(new CardLayout());
    private final JPanel invokeFields = new JPanel(new GridBagLayout());
    private final JPanel typeFields = new JPanel(new GridBagLayout());
    private final JPanel navigateFields = new JPanel(new GridBagLayout());

    public BlazorSamplerGui() {
        super();
        init();
    }

    private void init() {
        setLayout(new BorderLayout(0, 8));
        setBorder(makeBorder());
        add(makeTitlePanel(), BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints label = constraints(0, 0, 0);
        GridBagConstraints field = constraints(1, 1, 0);
        int row = 0;
        addRow(form, row++, label, field, "Server URL", serverUrl);
        addRow(form, row++, label, field, "Connection name", connection);
        addRow(form, row++, label, field, "Action", action);
        addRow(form, row++, label, field, "Timeout (ms)", timeout);

        buildNavigateCard(label, field);
        buildInvokeCard(label, field);
        buildTypeCard(label, field);
        actionCards.add(new JPanel(), "empty");
        actionCards.add(navigateFields, BlazorSampler.NAVIGATE);
        actionCards.add(invokeFields, BlazorSampler.INVOKE);
        actionCards.add(typeFields, BlazorSampler.TYPE);

        GridBagConstraints cards = constraints(0, 1, GridBagConstraints.BOTH);
        cards.gridwidth = 2;
        cards.gridy = row;
        cards.weighty = 1;
        form.add(actionCards, cards);

        add(form, BorderLayout.CENTER);
        action.addActionListener(event -> showActionCard());
        showActionCard();
    }

    private void buildNavigateCard(GridBagConstraints label, GridBagConstraints field) {
        addRow(navigateFields, 0, label, field, "Location", location);
    }

    private void buildInvokeCard(GridBagConstraints label, GridBagConstraints field) {
        int row = 0;
        addRow(invokeFields, row++, label, field, "Hub method", target);
        invokeFields.add(new JLabel("Arguments (JSON array)"), at(label, row));
        arguments.setLineWrap(true);
        field.gridy = row;
        field.fill = GridBagConstraints.BOTH;
        field.weighty = 1;
        invokeFields.add(new JScrollPane(arguments), field);
        field.weighty = 0;
        field.fill = GridBagConstraints.HORIZONTAL;
    }

    private void buildTypeCard(GridBagConstraints label, GridBagConstraints field) {
        int row = 0;
        JLabel valueLabel = new JLabel("Value");
        valueLabel.setFont(valueLabel.getFont().deriveFont(Font.BOLD));
        typeFields.add(valueLabel, at(label, row));
        field.gridy = row++;
        inputValue.setFont(inputValue.getFont().deriveFont(Font.PLAIN, inputValue.getFont().getSize() + 1f));
        typeFields.add(inputValue, field);

        typeHint.setText("Supports ${var}/CSV. Replay sends one request per keystroke (plus change) to mimic typing.");
        typeHint.setForeground(new Color(0x4A5568));
        typeHint.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
        GridBagConstraints hint = at(field, row++);
        hint.gridx = 0;
        hint.gridwidth = 2;
        typeFields.add(typeHint, hint);

        addRow(typeFields, row++, label, field, "Event types", eventTypes);
        addRow(typeFields, row++, label, field, "Event handler id", eventHandlerId);
        addRow(typeFields, row, label, field, "Component id", componentId);
    }

    private void showActionCard() {
        String selected = String.valueOf(action.getSelectedItem());
        CardLayout layout = (CardLayout) actionCards.getLayout();
        if (BlazorSampler.NAVIGATE.equals(selected)) {
            layout.show(actionCards, BlazorSampler.NAVIGATE);
        } else if (BlazorSampler.INVOKE.equals(selected)) {
            layout.show(actionCards, BlazorSampler.INVOKE);
        } else if (BlazorSampler.TYPE.equals(selected)) {
            layout.show(actionCards, BlazorSampler.TYPE);
        } else {
            layout.show(actionCards, "empty");
        }
    }

    private static void addRow(JPanel form, int row, GridBagConstraints label, GridBagConstraints field,
            String name, java.awt.Component component) {
        form.add(new JLabel(name), at(label, row));
        field.gridy = row;
        form.add(component, field);
    }

    private static GridBagConstraints at(GridBagConstraints source, int row) {
        GridBagConstraints copy = (GridBagConstraints) source.clone();
        copy.gridy = row;
        return copy;
    }

    private static GridBagConstraints constraints(int x, double weightx, int fillExtra) {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = x;
        constraints.weightx = weightx;
        constraints.fill = weightx > 0 ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
        if (fillExtra == GridBagConstraints.BOTH) {
            constraints.fill = GridBagConstraints.BOTH;
        }
        constraints.insets = new Insets(4, 4, 4, 4);
        constraints.anchor = GridBagConstraints.WEST;
        return constraints;
    }

    @Override
    public String getLabelResource() {
        return "bzm_blazor_sampler";
    }

    @Override
    public String getStaticLabel() {
        return "bzm - Blazor Server";
    }

    @Override
    public TestElement createTestElement() {
        BlazorSampler sampler = new BlazorSampler();
        modifyTestElement(sampler);
        return sampler;
    }

    @Override
    public void modifyTestElement(TestElement element) {
        super.configureTestElement(element);
        if (!(element instanceof BlazorSampler sampler)) {
            return;
        }
        sampler.setServerUrl(serverUrl.getText().trim());
        sampler.setConnection(connection.getText().trim());
        sampler.setAction(String.valueOf(action.getSelectedItem()));
        sampler.setLocation(location.getText().trim());
        sampler.setTarget(target.getText().trim());
        sampler.setArguments(arguments.getText().trim());
        sampler.setTimeout(timeout.getText().trim());
        sampler.setInputValue(inputValue.getText());
        sampler.setEventHandlerId(eventHandlerId.getText().trim());
        sampler.setComponentId(componentId.getText().trim());
        sampler.setEventTypes(eventTypes.getText().trim());
    }

    @Override
    public void configure(TestElement element) {
        super.configure(element);
        if (!(element instanceof BlazorSampler sampler)) {
            return;
        }
        serverUrl.setText(sampler.getServerUrl());
        connection.setText(sampler.getConnection());
        action.setSelectedItem(sampler.getAction());
        location.setText(sampler.getLocation());
        target.setText(sampler.getTarget());
        arguments.setText(sampler.getArguments());
        timeout.setText(sampler.getTimeout());
        inputValue.setText(sampler.getInputValue());
        eventHandlerId.setText(sampler.getEventHandlerId());
        componentId.setText(sampler.getComponentId());
        eventTypes.setText(sampler.getEventTypes());
        showActionCard();
    }

    @Override
    public void clearGui() {
        super.clearGui();
        serverUrl.setText("");
        connection.setText("blazor");
        action.setSelectedItem(BlazorSampler.CONNECT);
        location.setText("");
        target.setText("");
        arguments.setText("");
        timeout.setText("20000");
        inputValue.setText("");
        eventHandlerId.setText("0");
        componentId.setText("");
        eventTypes.setText("change");
        showActionCard();
    }
}
