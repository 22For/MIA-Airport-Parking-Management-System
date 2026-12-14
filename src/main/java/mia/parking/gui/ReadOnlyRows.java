/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.util.List;
import javax.swing.table.DefaultTableModel;

/** One model event per snapshot so filters and sorters run only once. */
final class ReadOnlyRows extends DefaultTableModel {
    ReadOnlyRows(String... columns) { super(columns, 0); }

    @Override public boolean isCellEditable(int row, int column) { return false; }

    void replace(List<Object[]> rows) {
        dataVector.clear();
        for (var row : rows) dataVector.add(convertToVector(row));
        fireTableDataChanged();
    }
}
