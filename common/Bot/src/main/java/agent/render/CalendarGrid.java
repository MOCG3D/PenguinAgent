package agent.render;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 月历网格纯计算：周一开头，自动适配每月天数与闰年（原 KT object 语义 1:1）。 */
public final class CalendarGrid {

    public enum CellState { SIGNED, MISSED, TODAY_PENDING, FUTURE }

    /** 单元格（原 KT data class）。 */
    public static final class Cell {
        public final Integer day;
        public final CellState state;

        public Cell(Integer day, CellState state) {
            this.day = day;
            this.state = state;
        }

        public Integer getDay() { return day; }
        public CellState getState() { return state; }
    }

    private CalendarGrid() { }

    /** 生成 month 的网格（含首尾补位空格）。 */
    public static List<Cell> build(YearMonth month, Set<LocalDate> signed, LocalDate today) {
        List<Cell> cells = new ArrayList<>();
        // DayOfWeek MONDAY=1 … SUNDAY=7；周一开头时前导空格 = value-1
        int leading = month.atDay(1).getDayOfWeek().getValue() - 1;
        for (int i = 0; i < leading; i++) cells.add(new Cell(null, CellState.FUTURE));
        for (int d = 1; d <= month.lengthOfMonth(); d++) {
            LocalDate date = month.atDay(d);
            CellState state;
            if (signed != null && signed.contains(date)) state = CellState.SIGNED;
            else if (date.isAfter(today)) state = CellState.FUTURE;
            else if (date.isEqual(today)) state = CellState.TODAY_PENDING;
            else state = CellState.MISSED;
            cells.add(new Cell(d, state));
        }
        while (cells.size() % 7 != 0) cells.add(new Cell(null, CellState.FUTURE));
        return cells;
    }

    /** 连续打卡：今天已签从今天起算，否则从昨天起算。 */
    public static int streak(Set<LocalDate> signed, LocalDate today) {
        if (signed == null || signed.isEmpty()) return 0;
        LocalDate day = signed.contains(today) ? today : today.minusDays(1);
        int count = 0;
        while (signed.contains(day)) {
            count++;
            day = day.minusDays(1);
        }
        return count;
    }
}
