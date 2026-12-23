package pl.kejlo.zutnik;

/** Visual variants of the scrollable plan-of-the-day widget; data and behavior are shared. */
enum PlanWidgetStyle {
    LIVE(R.layout.widget_plan_live, R.layout.widget_plan_live_item),
    BAND(R.layout.widget_plan_band, R.layout.widget_plan_band_item),
    GRAPHITE(R.layout.widget_plan_graphite, R.layout.widget_plan_graphite_item),
    RAIL(R.layout.widget_plan_rail, R.layout.widget_plan_rail_item),
    PASTEL(R.layout.widget_plan_pastel, R.layout.widget_plan_pastel_item);

    final int layout;
    final int itemLayout;

    PlanWidgetStyle(int layout, int itemLayout) {
        this.layout = layout;
        this.itemLayout = itemLayout;
    }

    static PlanWidgetStyle from(String name) {
        if (name != null) {
            for (PlanWidgetStyle style : values()) {
                if (style.name().equals(name)) return style;
            }
        }
        return LIVE;
    }
}
