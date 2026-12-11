package app.silenciador;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Capa transparente a pantalla completa que pinta "tapones" encima de WhatsApp. */
final class OverlayView extends View {

    static final int BLOCK = 0;    // mensaje de un bloqueado: tapado
    static final int QUOTE = 1;    // cita de un mensaje de un bloqueado: tapada
    static final int PREVIEW = 2;  // vista previa en la lista de chats: tapada
    static final int DOUBT = 3;    // remitente desconocido, tapado por si acaso
    static final int OK = 4;       // solo en diagnóstico: marco verde
    static final int UNKNOWN = 5;  // solo en diagnóstico: marco amarillo, sin tapar

    static final class Box {
        final Rect r;
        final int kind;

        Box(Rect r, int kind) {
            this.r = r;
            this.kind = kind;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Box)) return false;
            Box b = (Box) o;
            return kind == b.kind && r.equals(b.r);
        }

        @Override
        public int hashCode() {
            return r.hashCode() * 31 + kind;
        }
    }

    private List<Box> boxes = new ArrayList<>();
    private boolean diag;
    private boolean label = true;
    private final int[] loc = new int[2];
    private final Paint fill = new Paint();
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    OverlayView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * dp);
        text.setTextSize(12 * dp);
        text.setTextAlign(Paint.Align.CENTER);
    }

    void setOptions(boolean diag, boolean label) {
        if (this.diag != diag || this.label != label) {
            this.diag = diag;
            this.label = label;
            invalidate();
        }
    }

    void setBoxes(List<Box> b) {
        if (b.equals(boxes)) return;
        boxes = b;
        invalidate();
    }

    void clear() {
        if (boxes.isEmpty()) return;
        boxes = new ArrayList<>();
        invalidate();
    }

    boolean isEmpty() {
        return boxes.isEmpty();
    }

    private boolean night() {
        int m = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return m == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (boxes.isEmpty()) return;
        getLocationOnScreen(loc);
        c.save();
        c.translate(-loc[0], -loc[1]);

        boolean dark = night();
        // Colores parecidos al fondo de chat de WhatsApp para que el tapón no desentone.
        fill.setColor(dark ? Color.rgb(11, 20, 26) : Color.rgb(239, 234, 226));
        text.setColor(dark ? Color.rgb(110, 125, 135) : Color.rgb(140, 140, 135));

        for (Box b : boxes) {
            switch (b.kind) {
                case BLOCK:
                case QUOTE:
                case PREVIEW:
                case DOUBT:
                    c.drawRect(b.r, fill);
                    if (label && b.kind != PREVIEW && b.r.height() > 22 * dp) {
                        String t = b.kind == QUOTE ? "· cita oculta ·" : "· oculto ·";
                        float y = b.r.exactCenterY() - (text.descent() + text.ascent()) / 2f;
                        c.drawText(t, b.r.exactCenterX(), y, text);
                    }
                    if (diag) {
                        stroke.setColor(b.kind == DOUBT ? Color.YELLOW : Color.RED);
                        c.drawRect(b.r, stroke);
                    }
                    break;
                case OK:
                    if (diag) {
                        stroke.setColor(Color.GREEN);
                        c.drawRect(b.r, stroke);
                    }
                    break;
                case UNKNOWN:
                    if (diag) {
                        stroke.setColor(Color.YELLOW);
                        c.drawRect(b.r, stroke);
                    }
                    break;
            }
        }
        c.restore();
    }
}
