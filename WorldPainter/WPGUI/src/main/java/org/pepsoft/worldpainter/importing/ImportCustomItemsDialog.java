/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.importing;

import javax.swing.tree.DefaultTreeSelectionModel;
import org.pepsoft.worldpainter.util.TristateCheckBox;
import org.pepsoft.worldpainter.ColourScheme;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.WorldPainterDialog;

import javax.swing.*;
import javax.swing.event.TreeSelectionEvent;
import javax.swing.event.TreeSelectionListener;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.List;

/**
 *
 * @author Pepijn Schmitz
 */
public class ImportCustomItemsDialog extends WorldPainterDialog implements TreeSelectionListener {
    private final DefaultTreeSelectionModel checks = new DefaultTreeSelectionModel();

    private final java.util.Map<Object, List<TreePath>> leafPaths = new java.util.IdentityHashMap<>();

    private List<TreePath> indexLeaves(TreePath path) {
        List<TreePath> leaves = new java.util.ArrayList<>();
        Object node = path.getLastPathComponent();
        if (treeModel.isLeaf(node)) {
            leaves.add(path);
        } else {
            for (int i = 0; i < treeModel.getChildCount(node); i++) {
                leaves.addAll(indexLeaves(path.pathByAddingChild(treeModel.getChild(node, i))));
            }
        }
        leafPaths.put(node, leaves);
        return leaves;
    }

    private void toggle(TreePath path) {
        if (path == null) {
            return;
        }
        List<TreePath> leaves = leafPaths.get(path.getLastPathComponent());
        if (leaves.stream().allMatch(checks::isPathSelected)) {
            checks.removeSelectionPaths(leaves.toArray(TreePath[]::new));
        } else {
            checks.addSelectionPaths(leaves.toArray(TreePath[]::new));
        }
        treeCustomItems.repaint();
    }

    private void installChecks(CustomItemsTreeCellRenderer renderer) {
        JPanel row = new JPanel(new BorderLayout());
        TristateCheckBox check = new TristateCheckBox();
        row.add(check, BorderLayout.WEST);
        row.add(renderer, BorderLayout.CENTER);
        treeCustomItems.setCellRenderer((tree, value, selected, expanded, leaf, index, focus) -> {
            List<TreePath> leaves = leafPaths.getOrDefault(value, List.of());
            long count = leaves.stream().filter(checks::isPathSelected).count();
            check.setSelected(count > 0 && count == leaves.size());
            if (count > 0 && count < leaves.size()) {
                check.setMixed(true);
            }
            renderer.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, index, focus);
            return row;
        });
        treeCustomItems.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    toggle(treeCustomItems.getPathForLocation(e.getX(), e.getY()));
                }
            }
        });
        treeCustomItems.getInputMap().put(KeyStroke.getKeyStroke("SPACE"), "toggle");
        treeCustomItems.getActionMap().put("toggle", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                toggle(treeCustomItems.getLeadSelectionPath());
            }
        });
    }

    /**
     * Creates new form ImportCustomItemsDialog
     */
    public ImportCustomItemsDialog(Window parent, World2 world, ColourScheme colourScheme, CustomItemsTreeModel.ItemType itemType) {
        super(parent);
        
        initComponents();
        treeModel = new CustomItemsTreeModel(world, itemType);
        treeCustomItems.setModel(treeModel);
        indexLeaves(new TreePath(treeModel.getRoot()));
        installChecks(new CustomItemsTreeCellRenderer(colourScheme));
        expandAll(treeCustomItems);
        checks.addTreeSelectionListener(this);
        toggle(new TreePath(treeModel.getRoot()));
        labelWorld.setText(world.getName());

        getRootPane().setDefaultButton(buttonOK);
        scaleToUI();
        pack();
        scaleWindowToUI();
        setLocationRelativeTo(parent);
    }

    public List<Object> getSelectedItems() {
        return treeModel.getSelectedItems(checks.getSelectionPaths());
    }

    // TreeSelectionListener

    @Override
    public void valueChanged(TreeSelectionEvent e) {
        setControlStates();
    }

    private void expandAll(JTree tree) {
        for (int i = 0; i < tree.getRowCount(); i++) {
            tree.expandRow(i);
        }
    }

    private void setControlStates() {
        buttonOK.setEnabled(checks.getSelectionCount() > 0);
    }
    
    /**
     * This method is called from within the constructor to initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is always
     * regenerated by the Form Editor.
     */
    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        jLabel1 = new javax.swing.JLabel();
        labelWorld = new javax.swing.JLabel();
        jLabel3 = new javax.swing.JLabel();
        buttonCancel = new javax.swing.JButton();
        buttonOK = new javax.swing.JButton();
        jScrollPane1 = new javax.swing.JScrollPane();
        treeCustomItems = new javax.swing.JTree();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("Import Custom Items");

        jLabel1.setText("Selected world:");

        labelWorld.setText("jLabel2");

        jLabel3.setText("Select which custom item(s) you want to import:");

        buttonCancel.setText("Cancel");
        buttonCancel.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCancelActionPerformed(evt);
            }
        });

        buttonOK.setText("OK");
        buttonOK.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonOKActionPerformed(evt);
            }
        });


        jScrollPane1.setViewportView(treeCustomItems);

        javax.swing.GroupLayout layout = new javax.swing.GroupLayout(getContentPane());
        getContentPane().setLayout(layout);
        layout.setHorizontalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(layout.createSequentialGroup()
                .addContainerGap()
                .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                    .addComponent(jScrollPane1)
                    .addGroup(layout.createSequentialGroup()
                        .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                            .addGroup(layout.createSequentialGroup()
                                .addComponent(jLabel1)
                                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                                .addComponent(labelWorld))
                            .addComponent(jLabel3))
                        .addGap(0, 91, Short.MAX_VALUE))
                    .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, layout.createSequentialGroup()
                        .addGap(0, 0, Short.MAX_VALUE)
                        .addComponent(buttonOK)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonCancel)))
                .addContainerGap())
        );
        layout.setVerticalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, layout.createSequentialGroup()
                .addContainerGap()
                .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(jLabel1)
                    .addComponent(labelWorld))
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                .addComponent(jLabel3)
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                .addComponent(jScrollPane1, javax.swing.GroupLayout.DEFAULT_SIZE, 178, Short.MAX_VALUE)
                .addGap(18, 18, 18)
                .addGroup(layout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(buttonCancel)
                    .addComponent(buttonOK))
                .addContainerGap())
        );

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void buttonCancelActionPerformed(java.awt.event.ActionEvent evt) {//GEN-FIRST:event_buttonCancelActionPerformed
        cancel();
    }//GEN-LAST:event_buttonCancelActionPerformed

    private void buttonOKActionPerformed(java.awt.event.ActionEvent evt) {//GEN-FIRST:event_buttonOKActionPerformed
        ok();
    }//GEN-LAST:event_buttonOKActionPerformed

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JButton buttonCancel;
    private javax.swing.JButton buttonOK;
    private javax.swing.JLabel jLabel1;
    private javax.swing.JLabel jLabel3;
    private javax.swing.JScrollPane jScrollPane1;
    private javax.swing.JLabel labelWorld;
    private javax.swing.JTree treeCustomItems;
    // End of variables declaration//GEN-END:variables

    private final CustomItemsTreeModel treeModel;
}