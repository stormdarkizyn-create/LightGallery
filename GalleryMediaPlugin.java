package com.galeria.app;

import android.Manifest;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Size;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.PermissionState;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(
    name = "Media",
    permissions = {
        @Permission(alias = "photos", strings = {Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO}),
        @Permission(alias = "storage", strings = {Manifest.permission.READ_EXTERNAL_STORAGE})
    }
)
public class GalleryMediaPlugin extends Plugin {

    public static final int REQ_DELETE = 4721;

    private final ExecutorService analyzeExec = Executors.newSingleThreadExecutor();

    private String alias() {
        return Build.VERSION.SDK_INT >= 33 ? "photos" : "storage";
    }

    private boolean hasAccess() {
        return getPermissionState(alias()) == PermissionState.GRANTED;
    }

    private JSObject status() {
        JSObject ret = new JSObject();
        String value = hasAccess() ? "granted" : "denied";
        ret.put("publicStorage13Plus", value);
        ret.put("photos", value);
        return ret;
    }

    @PluginMethod
    public void checkPermissions(PluginCall call) {
        call.resolve(status());
    }

    @PluginMethod
    public void requestPermissions(PluginCall call) {
        if (hasAccess()) {
            call.resolve(status());
            return;
        }
        requestPermissionForAlias(alias(), call, "permissionsCallback");
    }

    @PermissionCallback
    private void permissionsCallback(PluginCall call) {
        call.resolve(status());
    }

    @PluginMethod
    public void getMedias(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        int limit = call.getData().optInt("quantity", 2000);
        JSArray medias = new JSArray();
        Uri collection = MediaStore.Files.getContentUri("external");
        String[] projection = {
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_TAKEN,
            MediaStore.Files.FileColumns.DATE_ADDED
        };
        String selection = MediaStore.Files.FileColumns.MIME_TYPE + " IN (?,?,?,?,?)";
        String[] args = {"image/jpeg", "image/jpg", "image/png", "image/gif", "video/mp4"};
        String order = MediaStore.Files.FileColumns.DATE_ADDED + " DESC";
        try (Cursor c = getContext().getContentResolver().query(collection, projection, selection, args, order)) {
            if (c != null) {
                int idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID);
                int nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME);
                int typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE);
                int bucketCol = c.getColumnIndex(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME);
                int takenCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_TAKEN);
                int addedCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED);
                while (c.moveToNext() && medias.length() < limit) {
                    long id = c.getLong(idCol);
                    int type = c.getInt(typeCol);
                    long taken = (takenCol >= 0 && !c.isNull(takenCol)) ? c.getLong(takenCol) : 0L;
                    long added = (addedCol >= 0 && !c.isNull(addedCol)) ? c.getLong(addedCol) : 0L;
                    long date = taken > 0 ? taken : added * 1000L;
                    Uri uri = ContentUris.withAppendedId(collection, id);
                    JSObject item = new JSObject();
                    item.put("id", id);
                    item.put("path", uri.toString());
                    item.put("fileName", c.getString(nameCol));
                    item.put("mediaType", type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ? "video" : "image");
                    item.put("bucket", (bucketCol >= 0 && !c.isNull(bucketCol)) ? c.getString(bucketCol) : "");
                    item.put("date", date);
                    medias.put(item);
                }
            }
            JSObject ret = new JSObject();
            ret.put("medias", medias);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Falha ao listar mídias: " + e.getMessage());
        }
    }

    @PluginMethod
    public void getThumbnail(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        long id = call.getData().optLong("id", 0L);
        boolean isVideo = "video".equals(call.getData().optString("type", "image"));
        ContentResolver cr = getContext().getContentResolver();
        try {
            Bitmap bmp;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri base = isVideo ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                Uri uri = ContentUris.withAppendedId(base, id);
                bmp = cr.loadThumbnail(uri, new Size(320, 320), null);
            } else if (isVideo) {
                bmp = MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null);
            } else {
                bmp = MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null);
            }
            if (bmp == null) {
                call.reject("Sem miniatura");
                return;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out);
            String b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            JSObject ret = new JSObject();
            ret.put("data", "data:image/jpeg;base64," + b64);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Falha na miniatura: " + e.getMessage());
        }
    }

    // Descobre se o id é imagem ou vídeo e devolve o endereço da tabela certa
    private Uri mediaUri(long id) {
        Uri files = MediaStore.Files.getContentUri("external");
        int type = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
        try (Cursor c = getContext().getContentResolver().query(
                files,
                new String[]{MediaStore.Files.FileColumns.MEDIA_TYPE},
                MediaStore.Files.FileColumns._ID + "=?",
                new String[]{String.valueOf(id)},
                null)) {
            if (c != null && c.moveToFirst()) type = c.getInt(0);
        } catch (Exception e) {
            // mantém o padrão de imagem
        }
        Uri base = (type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
            ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        return ContentUris.withAppendedId(base, id);
    }

    @PluginMethod
    public void deleteMedia(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        JSONArray ids = call.getData().optJSONArray("ids");
        if (ids == null || ids.length() == 0) {
            JSObject r = new JSObject();
            r.put("pending", false);
            r.put("deleted", 0);
            call.resolve(r);
            return;
        }
        ContentResolver cr = getContext().getContentResolver();
        List<Uri> uris = new ArrayList<>();
        try {
            for (int i = 0; i < ids.length(); i++) {
                uris.add(mediaUri(ids.getLong(i)));
            }
        } catch (Exception e) {
            call.reject("IDs inválidos: " + e.getMessage());
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                PendingIntent pi = MediaStore.createDeleteRequest(cr, uris);
                getActivity().startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
                JSObject r = new JSObject();
                r.put("pending", true);
                r.put("deleted", 0);
                call.resolve(r);
            } else {
                int deleted = 0;
                for (Uri u : uris) {
                    deleted += cr.delete(u, null, null);
                }
                JSObject r = new JSObject();
                r.put("pending", false);
                r.put("deleted", deleted);
                call.resolve(r);
            }
        } catch (Exception e) {
            call.reject("Falha ao apagar: " + e.getMessage());
        }
    }

    @PluginMethod
    public void saveCopy(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        String data = call.getData().optString("data", "");
        String name = call.getData().optString("name", "editada.jpg");
        int comma = data.indexOf(',');
        byte[] bytes = Base64.decode(comma >= 0 ? data.substring(comma + 1) : data, Base64.DEFAULT);
        ContentResolver cr = getContext().getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Galeria");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Galeria");
                dir.mkdirs();
                v.put(MediaStore.Images.Media.DATA, new File(dir, name).getAbsolutePath());
            }
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                call.reject("Não foi possível criar o arquivo");
                return;
            }
            try (OutputStream os = cr.openOutputStream(uri)) {
                if (os == null) {
                    call.reject("Sem acesso para gravar");
                    return;
                }
                os.write(bytes);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
            }
            JSObject r = new JSObject();
            r.put("id", ContentUris.parseId(uri));
            call.resolve(r);
        } catch (Exception e) {
            call.reject("Falha ao salvar: " + e.getMessage());
        }
    }

    // Carrega a imagem (ou a primeira imagem do vídeo) em tamanho reduzido para análise
    private Bitmap loadForAnalysis(long id, boolean isVideo) throws Exception {
        ContentResolver cr = getContext().getContentResolver();
        if (isVideo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                return cr.loadThumbnail(uri, new Size(512, 512), null);
            }
            return MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null);
        }
        Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(is, null, bounds);
        }
        int sample = 1;
        int max = Math.max(bounds.outWidth, bounds.outHeight);
        while (max / sample > 1024) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream is2 = cr.openInputStream(uri)) {
            return BitmapFactory.decodeStream(is2, null, opts);
        }
    }

    // Analisa um lote de mídias no aparelho: rótulos em inglês (o app traduz) e texto reconhecido
    @PluginMethod
    public void analyzeMedias(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        JSONArray ids = call.getData().optJSONArray("ids");
        JSONArray types = call.getData().optJSONArray("types");
        if (ids == null) {
            call.reject("Nenhum item para analisar");
            return;
        }
        analyzeExec.execute(() -> {
            ImageLabeler labeler = null;
            TextRecognizer recognizer = null;
            try {
                labeler = ImageLabeling.getClient(new ImageLabelerOptions.Builder().setConfidenceThreshold(0.35f).build());
                recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
                JSArray out = new JSArray();
                for (int i = 0; i < ids.length(); i++) {
                    JSObject entry = new JSObject();
                    try {
                        long id = ids.getLong(i);
                        boolean isVideo = types != null && "video".equals(types.optString(i));
                        entry.put("id", id);
                        Bitmap bmp = loadForAnalysis(id, isVideo);
                        if (bmp == null) {
                            entry.put("error", true);
                        } else {
                            InputImage img = InputImage.fromBitmap(bmp, 0);
                            List<ImageLabel> labels = Tasks.await(labeler.process(img));
                            Text text = Tasks.await(recognizer.process(img));
                            JSArray lab = new JSArray();
                            for (ImageLabel l : labels) {
                                JSObject o = new JSObject();
                                o.put("t", l.getText());
                                o.put("c", l.getConfidence());
                                lab.put(o);
                            }
                            String t = text.getText().replace('\n', ' ');
                            if (t.length() > 600) t = t.substring(0, 600);
                            entry.put("labels", lab);
                            entry.put("text", t);
                            bmp.recycle();
                        }
                    } catch (Exception e) {
                        entry.put("error", true);
                    }
                    out.put(entry);
                }
                JSObject ret = new JSObject();
                ret.put("results", out);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Falha na análise: " + e.getMessage());
            } finally {
                if (labeler != null) labeler.close();
                if (recognizer != null) recognizer.close();
            }
        });
    }

    // Compartilha uma ou várias mídias pelo menu de compartilhar do Android
    @PluginMethod
    public void shareMedias(PluginCall call) {
        if (!hasAccess()) {
            call.reject("Permissão não concedida");
            return;
        }
        JSONArray ids = call.getData().optJSONArray("ids");
        JSONArray types = call.getData().optJSONArray("types");
        if (ids == null || ids.length() == 0) {
            call.reject("Nada para compartilhar");
            return;
        }
        try {
            ArrayList<Uri> uris = new ArrayList<>();
            boolean allImages = true, allVideos = true;
            for (int i = 0; i < ids.length(); i++) {
                uris.add(mediaUri(ids.getLong(i)));
                boolean video = types != null && "video".equals(types.optString(i));
                if (video) allImages = false; else allVideos = false;
            }
            boolean multi = uris.size() > 1;
            Intent send = new Intent(multi ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND);
            if (multi) {
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            } else {
                send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            }
            send.setType(allImages ? "image/*" : (allVideos ? "video/*" : "*/*"));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "Compartilhar");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getActivity().startActivity(chooser);
            call.resolve();
        } catch (Exception e) {
            call.reject("Falha ao compartilhar: " + e.getMessage());
        }
    }

    // Nomes dos ícones de tela inicial (cada um é um "alias" declarado no manifest)
    private static final String[] LAUNCHER_ALIASES = {
        "BorboletaBranca", "BorboletaAmarela", "ArvoreVerde", "FlorBranca", "FlorColorida", "ArvoreBranca"
    };

    // Ativa só o alias escolhido e desativa os demais: o ícone da tela inicial muda
    @PluginMethod
    public void setLauncherIcon(PluginCall call) {
        String chosen = call.getData().optString("alias", "BorboletaBranca");
        PackageManager pm = getContext().getPackageManager();
        String pkg = getContext().getPackageName();
        try {
            for (String a : LAUNCHER_ALIASES) {
                ComponentName cn = new ComponentName(pkg, pkg + ".Icone" + a);
                int state = a.equals(chosen)
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
                pm.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP);
            }
            call.resolve();
        } catch (Exception e) {
            call.reject("Falha ao trocar o ícone: " + e.getMessage());
        }
    }

    @PluginMethod
    public void setOrientation(PluginCall call) {
        String mode = call.getData().optString("mode", "auto");
        final int orientation;
        if ("landscape".equals(mode)) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        } else if ("portrait".equals(mode)) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        } else {
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
        }
        getActivity().runOnUiThread(() -> getActivity().setRequestedOrientation(orientation));
        call.resolve();
    }
}
