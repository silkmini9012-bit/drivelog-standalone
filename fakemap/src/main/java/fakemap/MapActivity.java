package fakemap;

public class MapActivity extends android.app.Activity {
    @Override protected void onCreate(android.os.Bundle b) {
        super.onCreate(b);
        android.widget.TextView t = new android.widget.TextView(this);
        t.setPadding(40, 300, 40, 40);
        t.setText("FAKE " + getIntent().getDataString());
        setContentView(t);
    }
}
