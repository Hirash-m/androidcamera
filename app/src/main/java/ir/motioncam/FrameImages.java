package ir.motioncam;

import android.graphics.Bitmap;
import androidx.camera.core.ImageProxy;
import java.nio.ByteBuffer;

/** Sample the same YUV frame for a color preview and on-demand JPEG, without another camera stream. */
final class FrameImages {
    static Bitmap upright(ImageProxy frame,int maxEdge) {
        int rotation=frame.getImageInfo().getRotationDegrees();
        int iw=rotation%180==0?frame.getWidth():frame.getHeight();
        int ih=rotation%180==0?frame.getHeight():frame.getWidth();
        maxEdge=Math.min(maxEdge,Math.max(iw,ih));
        int w=Math.max(1,maxEdge*iw/Math.max(iw,ih)),h=Math.max(1,maxEdge*ih/Math.max(iw,ih));
        int[] pixels=new int[w*h]; ImageProxy.PlaneProxy[] planes=frame.getPlanes();
        ByteBuffer yb=planes[0].getBuffer().duplicate(), ub=planes[1].getBuffer().duplicate(), vb=planes[2].getBuffer().duplicate();
        int ybase=yb.position(),ubase=ub.position(),vbase=vb.position();
        for(int y=0;y<h;y++) for(int x=0;x<w;x++) {
            float nx=(x+.5f)/w,ny=(y+.5f)/h,sx=nx,sy=ny;
            switch(rotation) { case 90:sx=ny;sy=1-nx;break;case 180:sx=1-nx;sy=1-ny;break;case 270:sx=1-ny;sy=nx;break;default:break; }
            int px=Math.min(frame.getWidth()-1,(int)(sx*frame.getWidth())),py=Math.min(frame.getHeight()-1,(int)(sy*frame.getHeight()));
            int yy=(yb.get(ybase+py*planes[0].getRowStride()+px*planes[0].getPixelStride())&255)-16;
            int u=(ub.get(ubase+(py/2)*planes[1].getRowStride()+(px/2)*planes[1].getPixelStride())&255)-128;
            int v=(vb.get(vbase+(py/2)*planes[2].getRowStride()+(px/2)*planes[2].getPixelStride())&255)-128;
            int c=298*Math.max(0,yy);
            pixels[y*w+x]=0xff000000|clamp((c+409*v+128)>>8)<<16|clamp((c-100*u-208*v+128)>>8)<<8|clamp((c+516*u+128)>>8);
        }
        return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
    }
    private static int clamp(int v) { return Math.max(0,Math.min(255,v)); }
}
