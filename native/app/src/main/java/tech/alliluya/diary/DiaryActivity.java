package tech.alliluya.diary;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.content.Context;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.KeyStore;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.KeyGenerator;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

public final class DiaryActivity extends Activity {
    private static final int REQ_FILES = 41;
    private static final int REQ_FOLDER = 42;
    private static final int REQ_BACKUP_SAVE = 43;
    private static final int REQ_BACKUP_OPEN = 44;
    private static final int REQ_ORIGINAL_SAVE = 45;
    private static final int REQ_MIC_PERMISSION = 46;
    private static final int REQ_DIARY_EXPORT = 47;
    private static final int REQ_RAW_EXPORT = 48;
    private static final int KDF_ROUNDS = 310000;
    private static final int MAX_FILE_BYTES = 30 * 1024 * 1024;
    private static final int MAX_RECORDING_MS = 15 * 60 * 1000;
    private static final String PREFS = "diary_private_v1";
    private static final String KEY_ALIAS = "diary-notes-aes-key-v2";
    private static final String GREEN = "#315B46";
    private static final String INK = "#262923";
    private static final String MUTED = "#777A72";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<NoteSummary> notes = new ArrayList<>();
    private final ArrayList<NoteSummary> visibleNotes = new ArrayList<>();
    private Database database;
    private SharedPreferences preferences;
    private SecretKey key;
    private LinearLayout root;
    private Note selected;
    private int homeLoadToken = 0;
    private EditText titleInput;
    private EditText bodyInput;
    private TextView saveLabel;
    private TextView countLabel;
    private EditText searchInput;
    private NoteAdapter adapter;
    private Runnable saveRunnable;
    private ProgressDialog progressDialog;
    private Uri pendingOriginalUri;
    private byte[] pendingOriginalBytes;
    private String pendingOriginalName;
    private String pendingOriginalMime;
    private boolean awaitingPicker = false;
    private MediaRecorder recorder;
    private File recordingFile;
    private MediaPlayer mediaPlayer;
    private AlertDialog recordingDialog;
    private TextView recordingStatus;
    private Button stopRecordingButton;
    private byte[] pendingBackup;
    private Uri pendingBackupUri;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.rgb(244, 241, 235));
        getWindow().setNavigationBarColor(Color.rgb(244, 241, 235));
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        startNotebook();
    }

    private String startupStage = "Starting";
    private String startupProblem = "";
    private void startNotebook() {
        try {
            startupStage="Opening database";
            if(database==null)database=new Database(this);
            int count=database.count();
            startupStage="Opening Android encryption key";
            key=loadOrCreateDeviceKey();
            if(key==null)throw new IllegalStateException("Device key unavailable");
            startupStage="Opening notebook screen";
            if(preferences.contains("salt") && count>0)showLegacyMigration();
            else showHome();
        } catch(Exception | LinkageError e) {
            startupProblem=e.getClass().getSimpleName()+
                (e.getCause()==null?"":" / "+e.getCause().getClass().getSimpleName());
            showStorageError();
        }
    }

    @Override public void onBackPressed() {
        if (selected != null) { saveSelected(); showHome(); }
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        stopRecorderQuietly();
        if(mediaPlayer!=null){try{mediaPlayer.release();}catch(Exception ignored){}mediaPlayer=null;}
        worker.shutdown();
        super.onDestroy();
    }

    private void showHome() {
        selected = null;
        notes.clear();
        root = baseLayout();
        LinearLayout page = column(); page.setPadding(dp(20), dp(20), dp(20), dp(10)); root.addView(page, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout header = row(); header.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = text("Diary", 30, INK, Typeface.NORMAL); logo.setTypeface(Typeface.SERIF, Typeface.NORMAL); header.addView(logo, new LinearLayout.LayoutParams(0, -2, 1));page.addView(header);
        page.addView(label("LOCAL · ENCRYPTED · NO APP PASSWORD", 10, MUTED, Typeface.BOLD));
        countLabel = text(database.count() + (database.count() == 1 ? " note" : " notes"), 12, MUTED, Typeface.NORMAL); countLabel.setPadding(0, dp(9), 0, dp(15)); page.addView(countLabel);
        searchInput = edit("Search titles and previews", false); page.addView(searchInput, fullWidth());
        LinearLayout buttons = row(); buttons.setPadding(0, dp(10), 0, dp(6));
        Button add = button("New note", true); Button voice = button("Record voice", false);
        buttons.addView(add,new LinearLayout.LayoutParams(0,dp(46),1));LinearLayout.LayoutParams voiceLp=new LinearLayout.LayoutParams(0,dp(46),1);voiceLp.leftMargin=dp(8);buttons.addView(voice,voiceLp);page.addView(buttons);
        LinearLayout importRow = row();Button importFiles=button("Import files",false);Button importFolder=button("Import folder",false);importRow.addView(importFiles,new LinearLayout.LayoutParams(0,dp(42),1));LinearLayout.LayoutParams folderLp=new LinearLayout.LayoutParams(0,dp(42),1);folderLp.leftMargin=dp(8);importRow.addView(importFolder,folderLp);page.addView(importRow);
        LinearLayout utility = row(); Button backup=button("Encrypted backup",false);Button restore=button("Restore backup",false);utility.addView(backup,new LinearLayout.LayoutParams(0,dp(38),1));LinearLayout.LayoutParams restoreLp=new LinearLayout.LayoutParams(0,dp(38),1);restoreLp.leftMargin=dp(8);utility.addView(restore,restoreLp);page.addView(utility);
        Button analysisExport=button("Select all text notes & export",false);LinearLayout.LayoutParams exportLp=new LinearLayout.LayoutParams(-1,dp(38));exportLp.topMargin=dp(6);page.addView(analysisExport,exportLp);
        ListView list = new ListView(this); list.setDividerHeight(dp(1)); list.setDivider(new android.graphics.drawable.ColorDrawable(Color.rgb(229,225,216))); list.setCacheColorHint(Color.TRANSPARENT); list.setBackgroundColor(Color.TRANSPARENT);
        adapter = new NoteAdapter(); list.setAdapter(adapter);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, 0, 1); listLp.topMargin=dp(12); page.addView(list,listLp);
        list.setOnItemClickListener((parent,view,position,id)->openEditor(visibleNotes.get(position)));
        add.setOnClickListener(v -> { Note note=new Note();note.id=UUID.randomUUID().toString();note.created=System.currentTimeMillis();note.updated=note.created;note.title="";note.text="";worker.execute(()->database.write(note,key));showEditor(note); });
        voice.setOnClickListener(v->requestVoiceRecording());
        importFiles.setOnClickListener(v -> { Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("*/*");intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);launchPicker(intent,REQ_FILES); });
        importFolder.setOnClickListener(v -> { Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);launchPicker(intent,REQ_FOLDER); });
        backup.setOnClickListener(v -> saveBackup());restore.setOnClickListener(v->openBackup());analysisExport.setOnClickListener(v->confirmDiaryExport());
        searchInput.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){refreshVisible();}public void afterTextChanged(Editable e){}});
        refreshVisible();
        loadHomeSummaries(root);
    }

    private void openEditor(NoteSummary summary) {
        saveSelected();
        selected = null;
        LinearLayout placeholder = baseLayout(); root = placeholder;
        placeholder.setGravity(Gravity.CENTER);
        placeholder.addView(text("Opening note…", 16, MUTED, Typeface.NORMAL));
        worker.execute(() -> {
            Note note = database.readById(summary.id, key);
            runOnUiThread(() -> {
                if (root != placeholder) return;
                if (note == null) {
                    Toast.makeText(this, "This note could not be decrypted. Its stored data has been left untouched.", Toast.LENGTH_LONG).show();
                    showHome();
                } else showEditor(note);
            });
        });
    }

    private void showEditor(Note note) {
        selected = note; root=baseLayout();
        LinearLayout page=column();page.setPadding(dp(20),dp(18),dp(20),dp(14));root.addView(page,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout bar=row();bar.setGravity(Gravity.CENTER_VERTICAL);Button back=button("‹  Notes",false);bar.addView(back,new LinearLayout.LayoutParams(0,dp(42),1));Button delete=button("Delete",false);bar.addView(delete);page.addView(bar);
        TextView metadata=label((note.sourceName==null||note.sourceName.isEmpty()?"PRIVATE NOTE":"IMPORTED · "+note.sourceName)+"   ·   "+DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(note.updated)),10,MUTED,Typeface.NORMAL);metadata.setPadding(0,dp(11),0,dp(8));page.addView(metadata);
        titleInput=edit("Untitled note",false);titleInput.setTextSize(26);titleInput.setTypeface(Typeface.SERIF,Typeface.NORMAL);titleInput.setSingleLine(false);titleInput.setText(note.title==null?"":note.title);page.addView(titleInput,fullWidth());
        bodyInput=edit(note.attachmentOnly?"This file is saved as an encrypted attachment.":"Start writing…",false);bodyInput.setGravity(Gravity.TOP|Gravity.START);bodyInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);bodyInput.setTypeface(Typeface.SERIF);bodyInput.setTextSize(16);bodyInput.setPadding(dp(2),dp(15),dp(2),dp(15));bodyInput.setMinLines(10);bodyInput.setText(note.text==null?"":note.text);bodyInput.setEnabled(!note.attachmentOnly);LinearLayout.LayoutParams bodyLp=new LinearLayout.LayoutParams(-1,0,1);bodyLp.topMargin=dp(8);page.addView(bodyInput,bodyLp);
        LinearLayout footer=row();footer.setGravity(Gravity.CENTER_VERTICAL);saveLabel=text("Saved on this device",10,MUTED,Typeface.NORMAL);footer.addView(saveLabel,new LinearLayout.LayoutParams(0,-2,1));if(note.mime!=null&&note.mime.startsWith("audio/")){Button play=button("Play recording",false);footer.addView(play);play.setOnClickListener(v->playAudio(note));}Button original=button("Download original",false);original.setVisibility(note.original==null?View.GONE:View.VISIBLE);footer.addView(original);page.addView(footer);
        back.setOnClickListener(v->{saveSelected();showHome();});delete.setOnClickListener(v->confirmDelete(note));original.setOnClickListener(v->saveOriginal(note));
        TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){if(selected==null)return;selected.title=titleInput.getText().toString();selected.text=bodyInput.getText().toString();selected.updated=System.currentTimeMillis();updateSummary(selected);saveLabel.setText("Saving…");if(saveRunnable!=null)handler.removeCallbacks(saveRunnable);saveRunnable=()->{if(selected!=null&&selected.id.equals(note.id))saveSelected();};handler.postDelayed(saveRunnable,650);}public void afterTextChanged(Editable e){}};
        titleInput.addTextChangedListener(watcher);bodyInput.addTextChangedListener(watcher);titleInput.setSelection(titleInput.length());
    }

    private void saveSelected() {
        if(saveRunnable!=null)handler.removeCallbacks(saveRunnable);
        if(selected!=null&&key!=null){
            if(titleInput!=null&&bodyInput!=null&&!selected.attachmentOnly){selected.title=titleInput.getText().toString();selected.text=bodyInput.getText().toString();}
            selected.updated=System.currentTimeMillis();
            Note snapshot=copyNote(selected); SecretKey saveKey=key;
            worker.execute(()->database.write(snapshot,saveKey));
            updateSummary(selected);
        }
        saveRunnable=null;
    }

    private Note copyNote(Note source) {
        Note copy=new Note();copy.id=source.id;copy.title=source.title;copy.text=source.text;copy.sourceName=source.sourceName;copy.mime=source.mime;copy.original=source.original;copy.created=source.created;copy.updated=source.updated;copy.attachmentOnly=source.attachmentOnly;return copy;
    }

    private void confirmDelete(Note note) {
        new AlertDialog.Builder(this).setTitle("Delete this note?").setMessage("It will be removed from this phone. This cannot be undone.").setNegativeButton("Keep",null).setPositiveButton("Delete",(d,w)->{if(saveRunnable!=null)handler.removeCallbacks(saveRunnable);saveRunnable=null;worker.execute(()->database.delete(note.id));notes.removeIf(item->item.id.equals(note.id));selected=null;showHome();}).show();
    }

    private void refreshVisible() {
        if(adapter==null)return;visibleNotes.clear();String q=searchInput==null?"":searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        for(NoteSummary note:notes){String hay=((note.title==null?"":note.title)+" "+(note.preview==null?"":note.preview)+" "+(note.sourceName==null?"":note.sourceName)).toLowerCase(Locale.ROOT);if(q.isEmpty()||hay.contains(q))visibleNotes.add(note);}
        visibleNotes.sort((a,b)->Long.compare(b.updated,a.updated));adapter.notifyDataSetChanged();if(countLabel!=null)countLabel.setText(notes.size()+ (notes.size()==1?" note":" notes")+" · search covers titles and previews");
    }

    private void loadHomeSummaries(LinearLayout home) {
        final int token=++homeLoadToken; SecretKey loadKey=key;
        worker.execute(()->{
            ArrayList<NoteSummary> summaries;
            int storedCount;
            try {
                storedCount=database.count();
                final int total=storedCount;
                summaries=database.readSummaries(loadKey, batch -> runOnUiThread(()->{
                    if(root!=home||token!=homeLoadToken)return;
                    if(batch.size()==1)notes.clear(); notes.addAll(batch); refreshVisible();
                    if(countLabel!=null)countLabel.setText("Loading notes · "+notes.size()+" / "+total);
                }));
            }
            catch (RuntimeException | OutOfMemoryError e) {
                runOnUiThread(()->{if(root==home)Toast.makeText(this,"Could not list notes. Stored data was preserved.",Toast.LENGTH_LONG).show();});
                return;
            }
            runOnUiThread(()->{
                if(root!=home||token!=homeLoadToken)return;
                notes.clear();notes.addAll(summaries);
                if(countLabel!=null)countLabel.setText(storedCount+(storedCount==1?" note":" notes")+" · stored only on this phone");
                refreshVisible();
                if(summaries.size()<storedCount)Toast.makeText(this,"Some notes could not be decrypted; stored rows were preserved.",Toast.LENGTH_LONG).show();
            });
        });
    }

    private void updateSummary(Note note) {
        if(note==null)return;
        NoteSummary summary=null;
        for(NoteSummary item:notes)if(item.id.equals(note.id)){summary=item;break;}
        if(summary==null){summary=new NoteSummary();summary.id=note.id;notes.add(0,summary);}
        summary.title=note.title;summary.preview=note.text==null?"":note.text.substring(0,Math.min(400,note.text.length()));
        summary.sourceName=note.sourceName;summary.mime=note.mime;summary.updated=note.updated;
        if(adapter!=null)refreshVisible();
    }

    private void importUris(List<Uri> uris) {
        if(uris.isEmpty())return;SecretKey importKey=key;progressDialog=new ProgressDialog(this);progressDialog.setTitle("Importing privately");progressDialog.setMessage("Encrypting files on this phone…");progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progressDialog.setMax(uris.size());progressDialog.setProgress(0);progressDialog.setCancelable(false);progressDialog.show();
        worker.execute(()->{int success=0,failed=0,index=0;for(Uri uri:uris){try{Note note=readFile(uri);Encrypted encrypted=encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),importKey);database.writeEncrypted(note.id,note.updated,encrypted);success++;}catch(Exception e){failed++;}index++;final int current=index;runOnUiThread(()->{if(progressDialog!=null)progressDialog.setProgress(current);});}final int good=success,bad=failed;runOnUiThread(()->{if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}if(key==importKey){loadHomeSummaries(root);Toast.makeText(this,good+" files imported"+(bad>0?" · "+bad+" failed":""),Toast.LENGTH_LONG).show();}});});
    }

    private Note readFile(Uri uri) throws Exception {
        ContentResolver resolver=getContentResolver();String name=getDisplayName(uri);String mime=resolver.getType(uri);if(mime==null)mime="application/octet-stream";
        byte[] bytes;try(InputStream input=resolver.openInputStream(uri)){if(input==null)throw new Exception("Cannot open file");ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n,total=0;while((n=input.read(buffer))!=-1){total+=n;if(total>MAX_FILE_BYTES)throw new Exception("File larger than 30 MB");output.write(buffer,0,n);}bytes=output.toByteArray();}
        String ext=extension(name);boolean text=ext.equals("json")||ext.equals("txt")||ext.equals("md")||ext.equals("markdown")||ext.equals("csv")||ext.equals("html")||ext.equals("htm")||ext.equals("xml")||ext.equals("yaml")||ext.equals("yml")||ext.equals("log")||mime.startsWith("text/");
        Note note=new Note();note.id=UUID.randomUUID().toString();note.title=stripExtension(name);note.created=System.currentTimeMillis();note.updated=note.created;note.sourceName=name;note.mime=mime;note.original=Base64.encodeToString(bytes,Base64.NO_WRAP);note.attachmentOnly=!text;
        if(text){String raw=new String(bytes,StandardCharsets.UTF_8);note.text=raw;if(ext.equals("html")||ext.equals("htm")||"text/html".equalsIgnoreCase(mime)){note.text=htmlToPlainText(raw);}else if(ext.equals("json")){try{Object json=new JSONTokener(raw).nextValue();if(json instanceof JSONObject&&extractKeepNote((JSONObject)json,note)){/* readable note fields already extracted */}else note.text=json instanceof JSONObject?((JSONObject)json).toString(2):json instanceof JSONArray?((JSONArray)json).toString(2):raw;}catch(Exception ignored){}}}
        else note.text=name+"\n\nThis format is saved as an encrypted attachment. Its contents are not searchable. Download the original file to open it in another app.";
        return note;
    }

    private boolean extractKeepNote(JSONObject json,Note note) {
        JSONArray checklist=json.optJSONArray("listContent");
        if(!json.has("textContent")&&checklist==null)return false;
        String title=json.optString("title","").trim();
        if(!title.isEmpty())note.title=title;
        StringBuilder content=new StringBuilder();
        String text=json.optString("textContent","");
        if(!text.trim().isEmpty())content.append(looksLikeHtml(text)?htmlToPlainText(text):text.trim());
        if(checklist!=null){for(int i=0;i<checklist.length();i++){JSONObject item=checklist.optJSONObject(i);if(item==null)continue;String itemText=item.optString("text","").trim();if(itemText.isEmpty())continue;if(content.length()>0)content.append('\n');content.append(item.optBoolean("isChecked",false)?"☑ ":"☐ ").append(itemText);}}
        note.text=content.toString().trim();
        return true;
    }

    private boolean looksLikeHtml(String value) {
        return Pattern.compile("(?is)</?(?:html|body|p|div|br|span|ul|ol|li|b|strong|i|em|a)\\b[^>]*>").matcher(value).find();
    }

    private boolean normalizeImportedNote(Note note) {
        boolean changed=false;
        String ext=extension(note.sourceName==null?"":note.sourceName);
        if((ext.equals("html")||ext.equals("htm"))&&looksLikeHtml(note.text==null?"":note.text)){
            String clean=htmlToPlainText(note.text);
            if(!clean.equals(note.text)){note.text=clean;changed=true;}
        } else if(ext.equals("json")&&note.original!=null){
            try {
                String raw=new String(Base64.decode(note.original,Base64.DEFAULT),StandardCharsets.UTF_8);
                JSONObject keep=new JSONObject(raw);
                String oldTitle=note.title,oldText=note.text;
                if(extractKeepNote(keep,note)&&(!equals(oldTitle,note.title)||!equals(oldText,note.text)))changed=true;
            } catch(Exception ignored) { }
        }
        return changed;
    }

    private boolean equals(String first,String second) {
        return first==null?second==null:first.equals(second);
    }

    private void importFolder(Uri tree) {
        try{getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
        progressDialog=new ProgressDialog(this);progressDialog.setTitle("Reading folder");progressDialog.setMessage("Finding files…");progressDialog.setIndeterminate(true);progressDialog.setCancelable(false);progressDialog.show();
        worker.execute(()->{ArrayList<Uri> found=new ArrayList<>();try{ArrayDeque<String> pending=new ArrayDeque<>();pending.add(DocumentsContract.getTreeDocumentId(tree));while(!pending.isEmpty()){String parent=pending.removeFirst();Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);String[] projection={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_MIME_TYPE};try(Cursor cursor=getContentResolver().query(children,projection,null,null,null)){if(cursor==null)continue;while(cursor.moveToNext()){String id=cursor.getString(0),mime=cursor.getString(1);if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime))pending.addLast(id);else found.add(DocumentsContract.buildDocumentUriUsingTree(tree,id));}}}}catch(Exception ignored){}ArrayList<Uri> result=found;runOnUiThread(()->{if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}importUris(result);});});
    }

    private void saveOriginal(Note note) {
        if(note.original==null)return;pendingOriginalBytes=Base64.decode(note.original,Base64.DEFAULT);pendingOriginalName=note.sourceName==null?"note":note.sourceName;pendingOriginalMime=note.mime==null?"application/octet-stream":note.mime;Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType(pendingOriginalMime);intent.putExtra(Intent.EXTRA_TITLE,pendingOriginalName);launchPicker(intent,REQ_ORIGINAL_SAVE);
    }

    private void confirmDiaryExport(){new AlertDialog.Builder(this).setTitle("Select all text notes for analysis")
        .setMessage("This creates an UNENCRYPTED file containing note titles and text; attachment-only files and voice recordings are excluded. Save it only to a folder on this phone (for example Downloads), not cloud storage, and do not share it.")
        .setNegativeButton("Cancel",null).setPositiveButton("Choose local file",(d,w)->{Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/x-ndjson");intent.putExtra(Intent.EXTRA_TITLE,"diary-text-export.ndjson");launchPicker(intent,REQ_DIARY_EXPORT);}).show();}
    private void exportDiaryText(Uri uri){worker.execute(()->{int exported=0;OutputStream raw=null;try{raw=getContentResolver().openOutputStream(uri);if(raw==null)throw new Exception("No output stream");java.io.BufferedWriter out=new java.io.BufferedWriter(new java.io.OutputStreamWriter(raw,StandardCharsets.UTF_8));ArrayList<Note> exportNotes=database.readAll(key);exportNotes.sort((a,b)->Long.compare(a.created,b.created));for(Note note:exportNotes){if(note.attachmentOnly||note.mime!=null&&note.mime.startsWith("audio/"))continue;JSONObject row=new JSONObject();row.put("title",note.title==null?"":note.title);row.put("text",note.text==null?"":note.text);out.write(row.toString());out.newLine();exported++;}out.flush();raw.close();final int count=exported;runOnUiThread(()->Toast.makeText(this,count+" text notes exported. This file is unencrypted.",Toast.LENGTH_LONG).show());}catch(Exception e){try{if(raw!=null)raw.close();}catch(Exception ignored){}runOnUiThread(()->Toast.makeText(this,"Could not export note text.",Toast.LENGTH_LONG).show());}});}

    private void requestVoiceRecording(){if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},REQ_MIC_PERMISSION);return;}showRecordingDialog();}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grantResults){super.onRequestPermissionsResult(request,permissions,grantResults);if(request==REQ_MIC_PERMISSION&&grantResults.length>0&&grantResults[0]==PackageManager.PERMISSION_GRANTED)showRecordingDialog();else if(request==REQ_MIC_PERMISSION)Toast.makeText(this,"Microphone access was not granted.",Toast.LENGTH_SHORT).show();}
    private void showRecordingDialog(){recordingStatus=text("Ready. Recording stays on this phone.",14,INK,Typeface.NORMAL);recordingStatus.setPadding(dp(20),dp(16),dp(20),dp(16));recordingDialog=new AlertDialog.Builder(this).setTitle("Voice note").setView(recordingStatus).setNegativeButton("Cancel",(d,w)->stopRecorderQuietly()).setPositiveButton("Start recording",null).setNeutralButton("Stop & save",null).create();recordingDialog.setOnShowListener(d->{Button start=recordingDialog.getButton(AlertDialog.BUTTON_POSITIVE);Button stop=recordingDialog.getButton(AlertDialog.BUTTON_NEUTRAL);stop.setEnabled(false);start.setOnClickListener(v->startRecording());stop.setOnClickListener(v->finishRecording());});recordingDialog.show();}
    private void startRecording(){
        try{
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestVoiceRecording();return;}
            recordingFile=File.createTempFile("diary-voice-",".m4a",getCacheDir());
            recorder=Build.VERSION.SDK_INT>=Build.VERSION_CODES.S?new MediaRecorder(this):new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(96000);
            recorder.setMaxDuration(MAX_RECORDING_MS);
            recorder.setOutputFile(recordingFile.getAbsolutePath());
            recorder.setOnInfoListener((mr,what,extra)->{if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED)handler.post(this::finishRecording);});
            recorder.prepare();recorder.start();
            recordingStatus.setText("Recording… up to 15 minutes");
            recordingDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            recordingDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
        }catch(Exception e){stopRecorderQuietly();Toast.makeText(this,"Could not start recording. Check microphone permission and try again.",Toast.LENGTH_LONG).show();}
    }
    private void finishRecording(){
        if(recorder==null)return;
        MediaRecorder active=recorder;recorder=null;
        boolean stopped=true;
        try{active.stop();}catch(Exception e){stopped=false;}
        try{active.release();}catch(Exception ignored){}
        if(recordingDialog!=null){recordingDialog.dismiss();recordingDialog=null;}
        File completed=recordingFile;recordingFile=null;
        if(!stopped||completed==null||!completed.exists()||completed.length()<512){
            if(completed!=null)completed.delete();
            Toast.makeText(this,"Recording was too short or could not be finalized.",Toast.LENGTH_SHORT).show();
            return;
        }
        SecretKey saveKey=key;
        Toast.makeText(this,"Saving encrypted voice note…",Toast.LENGTH_SHORT).show();
        worker.execute(()->{
            Note note=new Note();boolean saved=false;
            try{
                byte[] bytes;
                try(FileInputStream in=new FileInputStream(completed)){bytes=readAll(in,MAX_FILE_BYTES);}
                note.id=UUID.randomUUID().toString();note.created=note.updated=System.currentTimeMillis();
                note.title="Voice note · "+DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(note.created));
                note.text="Voice recording · tap Play to listen";note.sourceName="voice-note.m4a";note.mime="audio/mp4";
                note.original=Base64.encodeToString(bytes,Base64.NO_WRAP);note.attachmentOnly=true;
                Encrypted encrypted=encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),saveKey);
                database.writeEncrypted(note.id,note.updated,encrypted);saved=true;
            }catch(Exception e){android.util.Log.e("Diary","Voice note could not be saved",e);}
            if(saved)completed.delete();
            final boolean success=saved;final Note savedNote=note;
            runOnUiThread(()->{
                if(success){updateSummary(savedNote);Toast.makeText(this,"Voice note saved on this phone.",Toast.LENGTH_SHORT).show();}
                else Toast.makeText(this,"Could not save the recording. Its temporary file was kept in app cache.",Toast.LENGTH_LONG).show();
            });
        });
    }
    private void stopRecorderQuietly(){if(recorder!=null){try{recorder.stop();}catch(Exception ignored){}try{recorder.release();}catch(Exception ignored){}recorder=null;}if(recordingFile!=null){recordingFile.delete();recordingFile=null;}if(recordingDialog!=null&&recordingDialog.isShowing()){recordingDialog.dismiss();recordingDialog=null;}}
    private void playAudio(Note note){File playback=null;try{if(mediaPlayer!=null){mediaPlayer.stop();mediaPlayer.release();mediaPlayer=null;}playback=File.createTempFile("diary-play-",".m4a",getCacheDir());byte[] data=Base64.decode(note.original,Base64.DEFAULT);try(FileOutputStream out=new FileOutputStream(playback)){out.write(data);}mediaPlayer=new MediaPlayer();File cleanup=playback;mediaPlayer.setDataSource(playback.getAbsolutePath());mediaPlayer.setOnCompletionListener(mp->{try{mp.release();}catch(Exception ignored){}mediaPlayer=null;cleanup.delete();});mediaPlayer.prepare();mediaPlayer.start();Toast.makeText(this,"Playing voice note",Toast.LENGTH_SHORT).show();}catch(Exception e){if(playback!=null)playback.delete();Toast.makeText(this,"Could not play recording.",Toast.LENGTH_LONG).show();}}

    private void saveBackup() {
        EditText password=edit("Backup password (at least 8 characters)",true);
        EditText confirm=edit("Confirm backup password",true);
        LinearLayout fields=column();fields.setPadding(dp(20),dp(4),dp(20),0);fields.addView(password);fields.addView(confirm);
        new AlertDialog.Builder(this).setTitle("Create encrypted backup")
            .setMessage("Choose a separate password for this backup. It is not needed to open Diary.")
            .setView(fields).setNegativeButton("Cancel",null).setPositiveButton("Continue",(d,w)->{
                String first=password.getText().toString(),second=confirm.getText().toString();
                if(first.length()<8||!first.equals(second)){Toast.makeText(this,"Use matching passwords with at least 8 characters.",Toast.LENGTH_LONG).show();return;}
                worker.execute(()->{try{byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);SecretKeySpec backupKey=derive(first,salt);Encrypted verifier=encrypt("DIARY_BACKUP_V2".getBytes(StandardCharsets.UTF_8),backupKey);JSONObject out=new JSONObject();out.put("format","diary-encrypted-backup");out.put("version",2);out.put("created",System.currentTimeMillis());out.put("salt",Base64.encodeToString(salt,Base64.NO_WRAP));out.put("verifierIv",Base64.encodeToString(verifier.iv,Base64.NO_WRAP));out.put("verifierCipher",Base64.encodeToString(verifier.ciphertext,Base64.NO_WRAP));JSONArray records=new JSONArray();for(Note note:database.readAll(key)){Encrypted encrypted=encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),backupKey);JSONObject item=new JSONObject();item.put("id",note.id);item.put("updated",note.updated);item.put("iv",Base64.encodeToString(encrypted.iv,Base64.NO_WRAP));item.put("ciphertext",Base64.encodeToString(encrypted.ciphertext,Base64.NO_WRAP));records.put(item);}out.put("records",records);pendingBackup=out.toString().getBytes(StandardCharsets.UTF_8);runOnUiThread(()->{Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/json");intent.putExtra(Intent.EXTRA_TITLE,"diary-encrypted-backup.json");launchPicker(intent,REQ_BACKUP_SAVE);});}catch(Exception e){runOnUiThread(()->Toast.makeText(this,"Could not prepare encrypted backup.",Toast.LENGTH_LONG).show());}});
            }).show();
    }
    private void openBackup() {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/json");launchPicker(intent,REQ_BACKUP_OPEN);}

    private void launchPicker(Intent intent,int requestCode){awaitingPicker=true;startActivityForResult(intent,requestCode);}

    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);awaitingPicker=false;if(request==REQ_RAW_EXPORT){if(result==RESULT_OK&&data!=null&&data.getData()!=null)exportRawRecovery(data.getData());return;}if(result!=RESULT_OK||data==null||data.getData()==null&&data.getClipData()==null)return;Uri uri=data.getData();if(request==REQ_FILES){ArrayList<Uri> files=new ArrayList<>();if(data.getClipData()!=null){for(int i=0;i<data.getClipData().getItemCount();i++)files.add(data.getClipData().getItemAt(i).getUri());}else if(uri!=null)files.add(uri);importUris(files);}else if(request==REQ_FOLDER&&uri!=null)importFolder(uri);else if(request==REQ_BACKUP_OPEN&&uri!=null)restoreBackup(uri);else if(request==REQ_BACKUP_SAVE&&uri!=null)writeBytes(uri,pendingBackup);else if(request==REQ_ORIGINAL_SAVE&&uri!=null)writeBytes(uri,pendingOriginalBytes);else if(request==REQ_DIARY_EXPORT&&uri!=null)exportDiaryText(uri);}

    private void restoreBackup(Uri uri) {
        if(preferences.contains("salt")||database.count()>0){Toast.makeText(this,"Restore is available only in a new empty notebook.",Toast.LENGTH_LONG).show();return;}
        try {
            String raw;
            try(InputStream input=getContentResolver().openInputStream(uri)){raw=new String(readAll(input,12*1024*1024),StandardCharsets.UTF_8);}
            JSONObject backup=new JSONObject(raw);
            if(!"diary-encrypted-backup".equals(backup.optString("format"))||(backup.optInt("version")!=1&&backup.optInt("version")!=2))throw new Exception("Not a Diary encrypted backup");
            EditText field=edit("Backup passphrase",true);
            new AlertDialog.Builder(this).setTitle("Restore encrypted backup").setMessage("Enter the passphrase used to create this backup.").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Restore",(dialog,which)->{
                String entered=field.getText().toString();
                worker.execute(()->{
                    try {
                        byte[] salt=Base64.decode(backup.getString("salt"),Base64.DEFAULT);
                        SecretKeySpec restoreKey=derive(entered,salt);
                        Encrypted verifier=new Encrypted(Base64.decode(backup.getString("verifierIv"),Base64.DEFAULT),Base64.decode(backup.getString("verifierCipher"),Base64.DEFAULT));
                        String verifierText=new String(decrypt(verifier,restoreKey),StandardCharsets.UTF_8);
                        if(!(backup.optInt("version")==1?"DIARY_PRIVATE_V1":"DIARY_BACKUP_V2").equals(verifierText))throw new Exception("Wrong passphrase");
                        JSONArray rows=backup.getJSONArray("records");
                        for(int i=0;i<rows.length();i++){JSONObject item=rows.getJSONObject(i);Encrypted old=new Encrypted(Base64.decode(item.getString("iv"),Base64.DEFAULT),Base64.decode(item.getString("ciphertext"),Base64.DEFAULT));byte[] plain=decrypt(old,restoreKey);Note note=Note.fromJson(item.getString("id"),item.optLong("updated",System.currentTimeMillis()),new String(plain,StandardCharsets.UTF_8));normalizeImportedNote(note);database.write(note,key);}
                        preferences.edit().remove("salt").remove("verifierIv").remove("verifierCipher").apply();
                        runOnUiThread(this::showHome);
                    } catch(Exception e) {runOnUiThread(()->Toast.makeText(this,"Could not restore. Check the passphrase and backup.",Toast.LENGTH_LONG).show());}
                });
            }).show();
        } catch(Exception e) {Toast.makeText(this,"That backup file could not be read.",Toast.LENGTH_LONG).show();}
    }

    private void writeBytes(Uri uri,byte[] bytes){if(bytes==null)return;worker.execute(()->{try(OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new Exception("No output stream");out.write(bytes);runOnUiThread(()->Toast.makeText(this,"Saved.",Toast.LENGTH_SHORT).show());}catch(Exception e){runOnUiThread(()->Toast.makeText(this,"Could not save file.",Toast.LENGTH_LONG).show());}});}
    private byte[] readAll(InputStream input,int max)throws Exception{if(input==null)throw new Exception("File cannot be opened");ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n,total=0;while((n=input.read(buffer))!=-1){total+=n;if(total>max)throw new Exception("File too large");output.write(buffer,0,n);}return output.toByteArray();}
    private String getDisplayName(Uri uri){try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return c.getString(0);}return "Imported note";}
    private String extension(String name){int p=name.lastIndexOf('.');return p<0?"":name.substring(p+1).toLowerCase(Locale.ROOT);}
    private String stripExtension(String name){int p=name.lastIndexOf('.');return p>0?name.substring(0,p):name;}

    private String htmlToPlainText(String html) {
        String source=html==null?"":html;
        Matcher body=Pattern.compile("(?is)<body\\b[^>]*>(.*?)</body\\s*>").matcher(source);
        if(body.find())source=body.group(1);
        source=source.replaceAll("(?is)<!--.*?-->","");
        source=removeElementBlocks(source,"script|style|head|svg|noscript|template|iframe|object");
        source=removeHiddenBlocks(source);
        source=removeExportMetadata(source);
        source=source.replaceAll("(?is)<(meta|link|base|input|source|img)\\b[^>]*>","");
        String plain=android.text.Html.fromHtml(source,android.text.Html.FROM_HTML_MODE_COMPACT).toString();
        plain=plain.replace('\r','\n').replace('\u00a0',' ').replaceAll("[\\u200B-\\u200D\\uFEFF]","");
        plain=plain.replaceAll("[ \\t]+\\n","\n").replaceAll("\\n[ \\t]+","\n").replaceAll("\\n{3,}","\n\n");
        return plain.trim();
    }

    private String removeElementBlocks(String html,String names) {
        Pattern pattern=Pattern.compile("(?is)<("+names+")\\b[^>]*>.*?</\\1\\s*>");
        String value=html;Matcher matcher=pattern.matcher(value);int passes=0;
        while(matcher.find()&&passes++<20){value=matcher.replaceAll("");matcher=pattern.matcher(value);}
        return value;
    }

    private String removeHiddenBlocks(String html) {
        Pattern pattern=Pattern.compile("(?is)<([a-z][a-z0-9:-]*)\\b(?=[^>]*(?:\\shidden(?:\\s|=|>)|aria-hidden\\s*=\\s*['\\\"]true['\\\"]|style\\s*=\\s*['\\\"][^'\\\"]*(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden)[^'\\\"]*['\\\"])[^>]*)>.*?</\\1\\s*>");
        String value=html;Matcher matcher=pattern.matcher(value);int passes=0;
        while(matcher.find()&&passes++<20){value=matcher.replaceAll("");matcher=pattern.matcher(value);}
        return value;
    }

    private String removeExportMetadata(String html) {
        String markers="metadata|note[-_ ]?(meta|info|footer)|timestamp|created[-_ ]?(date|time)|modified[-_ ]?(date|time)|updated[-_ ]?(date|time)|labels?|export[-_ ]?info|note[-_ ]?id|uuid";
        Pattern pattern=Pattern.compile("(?is)<([a-z][a-z0-9:-]*)\\b(?=[^>]*(?:class|id)\\s*=\\s*['\\\"][^'\\\"]*(?:"+markers+")[^'\\\"]*['\\\"])[^>]*>.*?</\\1\\s*>");
        String value=html;Matcher matcher=pattern.matcher(value);int passes=0;
        while(matcher.find()&&passes++<20){value=matcher.replaceAll("");matcher=pattern.matcher(value);}
        return value;
    }

    private SecretKey loadOrCreateDeviceKey() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(KEY_ALIAS)) {
            SecretKey existing=(SecretKey)store.getKey(KEY_ALIAS,null);
            if(existing==null)throw new IllegalStateException("Existing key unavailable");
            return existing;
        }
        if(database.count()>0 && !preferences.contains("salt"))throw new IllegalStateException("Existing notes have no matching device key; data preserved");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
    private void showStorageError(){
        root=baseLayout();root.setPadding(dp(22),dp(32),dp(22),dp(20));
        root.addView(text("Diary recovery",28,INK,Typeface.BOLD));
        TextView explanation=text("The notebook could not open. Your stored notes have not been removed. Do not uninstall Diary or clear its storage.",16,INK,Typeface.NORMAL);
        explanation.setPadding(0,dp(16),0,dp(16));root.addView(explanation);
        root.addView(text("Stage: "+startupStage+"\nError: "+startupProblem,14,MUTED,Typeface.NORMAL));
        Button retry=button("Retry opening",true);root.addView(retry,fullWidth());
        retry.setOnClickListener(v->startNotebook());
        if(preferences!=null && preferences.contains("salt") && database!=null){
            Button legacy=button("Open older notebook read-only",false);root.addView(legacy,fullWidth());
            legacy.setOnClickListener(v->legacyReadOnlyPrompt());
        }
        if(database!=null){
            Button export=button("Export encrypted recovery copy",false);root.addView(export,fullWidth());
            export.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Encrypted recovery copy")
                .setMessage("Copies encrypted rows only. Recovery may still require the original device key or old passphrase. Choose a local folder to keep it private.")
                .setNegativeButton("Cancel",null).setPositiveButton("Choose file",(d,w)->{
                    Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/json");
                    intent.putExtra(Intent.EXTRA_TITLE,"diary-encrypted-recovery.json");
                    launchPicker(intent,REQ_RAW_EXPORT);
                }).show());
        }
    }
    private void legacyReadOnlyPrompt(){
        EditText field=edit("Previous notebook passphrase",true);
        new AlertDialog.Builder(this).setTitle("Open older notebook read-only").setView(field)
            .setNegativeButton("Cancel",null).setPositiveButton("Open",(d,w)->{
                String pass=field.getText().toString();
                worker.execute(()->{
                    try{
                        SecretKey oldKey=derive(pass,Base64.decode(preferences.getString("salt",""),Base64.DEFAULT));
                        Encrypted verifier=new Encrypted(Base64.decode(preferences.getString("verifierIv",""),Base64.DEFAULT),
                            Base64.decode(preferences.getString("verifierCipher",""),Base64.DEFAULT));
                        if(!"DIARY_PRIVATE_V1".equals(new String(decrypt(verifier,oldKey),StandardCharsets.UTF_8)))
                            throw new IllegalArgumentException("Incorrect passphrase");
                        ArrayList<NoteSummary> list=database.readSummaries(oldKey, ignored->{});
                        runOnUiThread(()->showReadOnlyList(list,oldKey));
                    }catch(Exception | OutOfMemoryError e){
                        runOnUiThread(()->Toast.makeText(this,"Could not unlock the old notebook. Stored rows were preserved.",Toast.LENGTH_LONG).show());
                    }
                });
            }).show();
    }
    private void showReadOnlyList(ArrayList<NoteSummary> list,SecretKey oldKey){
        root=baseLayout();root.setPadding(dp(16),dp(20),dp(16),dp(16));
        root.addView(text("Read-only notebook",24,INK,Typeface.BOLD));
        root.addView(text("No changes are written to your notebook.",14,MUTED,Typeface.NORMAL));
        ArrayList<String> titles=new ArrayList<>();
        for(NoteSummary n:list)titles.add(n.title==null||n.title.isEmpty()?"Untitled note":n.title);
        ListView view=new ListView(this);
        view.setAdapter(new android.widget.ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,titles));
        root.addView(view,new LinearLayout.LayoutParams(-1,0,1));
        view.setOnItemClickListener((parent,cell,position,id)->worker.execute(()->{
            Note note=database.readById(list.get(position).id,oldKey);
            runOnUiThread(()->new AlertDialog.Builder(this).setTitle(note==null?"Note unavailable":note.title)
                .setMessage(note==null?"This row could not be decrypted. It was left untouched.":
                    (note.text==null?"":note.text.substring(0,Math.min(note.text.length(),100000))))
                .setPositiveButton("Close",null).show());
        }));
        Button back=button("Back to recovery",false);root.addView(back,fullWidth());
        back.setOnClickListener(v->showStorageError());
    }
    private void exportRawRecovery(Uri uri){
        worker.execute(()->{
            try(OutputStream out=getContentResolver().openOutputStream(uri)){
                if(out==null)throw new IllegalStateException("No output");
                java.io.Writer writer=new java.io.OutputStreamWriter(out,StandardCharsets.UTF_8);
                writer.write("{\"format\":\"diary-raw-encrypted-recovery\",\"version\":1");
                if(preferences.contains("salt")){
                    for(String field:new String[]{"salt","verifierIv","verifierCipher"}){
                        writer.write(","+JSONObject.quote(field)+":"+JSONObject.quote(preferences.getString(field,"")));
                    }
                }
                writer.write(",\"rows\":[");
                ArrayList<String> ids=new ArrayList<>();
                try(Cursor c=database.getReadableDatabase().rawQuery("SELECT id FROM notes",null)){
                    while(c.moveToNext())ids.add(c.getString(0));
                }
                boolean first=true;
                for(String id:ids){
                    Encrypted row=database.readEncryptedById(id);
                    if(row==null)throw new IllegalStateException("Missing row");
                    if(!first)writer.write(",");first=false;
                    writer.write("{\"id\":"+JSONObject.quote(id)+",\"iv\":"+JSONObject.quote(Base64.encodeToString(row.iv,Base64.NO_WRAP))+",\"ciphertext\":\"");
                    final int chunk=196608; // divisible by three for concatenated Base64
                    for(int pos=0;pos<row.ciphertext.length;pos+=chunk){
                        byte[] part=java.util.Arrays.copyOfRange(row.ciphertext,pos,Math.min(pos+chunk,row.ciphertext.length));
                        writer.write(Base64.encodeToString(part,Base64.NO_WRAP));
                    }
                    writer.write("\"}");
                }
                writer.write("]}");writer.flush();
                runOnUiThread(()->Toast.makeText(this,"Encrypted recovery copy saved.",Toast.LENGTH_LONG).show());
            }catch(Exception | OutOfMemoryError e){
                runOnUiThread(()->Toast.makeText(this,"Copy failed. Original rows were left untouched.",Toast.LENGTH_LONG).show());
            }
        });
    }
    private void showLegacyMigration(){
        EditText field=edit("Previous app passphrase",true);
        new AlertDialog.Builder(this).setTitle("Convert old notebook")
            .setMessage("Enter the previous passphrase to convert the notebook on this phone. Existing notes are preserved.")
            .setView(field).setNegativeButton("Close",(d,w)->finish())
            .setPositiveButton("Convert",(d,w)->{
                String pass=field.getText().toString();
                worker.execute(()->{
                    try {
                        SecretKeySpec oldKey=derive(pass,Base64.decode(preferences.getString("salt",""),Base64.DEFAULT));
                        Encrypted verifier=new Encrypted(Base64.decode(preferences.getString("verifierIv",""),Base64.DEFAULT),
                            Base64.decode(preferences.getString("verifierCipher",""),Base64.DEFAULT));
                        if(!"DIARY_PRIVATE_V1".equals(new String(decrypt(verifier,oldKey),StandardCharsets.UTF_8)))
                            throw new IllegalArgumentException("Incorrect passphrase");
                        database.convertLegacyRows(oldKey,key);
                        preferences.edit().remove("salt").remove("verifierIv").remove("verifierCipher").apply();
                        runOnUiThread(this::showHome);
                    } catch(Exception | OutOfMemoryError e) {
                        runOnUiThread(()->{
                            Toast.makeText(this,"Conversion failed. Stored rows were preserved.",Toast.LENGTH_LONG).show();
                            showLegacyMigration();
                        });
                    }
                });
            }).show();
    }
    private SecretKeySpec derive(String pass,byte[] salt)throws Exception{PBEKeySpec spec=new PBEKeySpec(pass.toCharArray(),salt,KDF_ROUNDS,256);byte[] material=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();spec.clearPassword();return new SecretKeySpec(material,"AES");}
    private Encrypted encrypt(byte[] plain,SecretKey secret)throws Exception{Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,secret);return new Encrypted(cipher.getIV(),cipher.doFinal(plain));}
    private byte[] decrypt(Encrypted encrypted,SecretKey secret)throws Exception{Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,secret,new GCMParameterSpec(128,encrypted.iv));return cipher.doFinal(encrypted.ciphertext);}

    private LinearLayout baseLayout(){LinearLayout l=column();l.setBackgroundColor(Color.rgb(244,241,235));setContentView(l);return l;}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);return l;}
    private TextView text(String value,int size,int color,int style){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setTypeface(Typeface.DEFAULT,style);return t;}
    private TextView text(String value,int size,String color,int style){return text(value,size,Color.parseColor(color),style);}
    private TextView label(String value,int size,String color,int style){TextView t=text(value,size,Color.parseColor(color),style);t.setLetterSpacing(.08f);return t;}
    private EditText edit(String hint,boolean password){EditText e=new EditText(this);e.setSingleLine(!password);e.setHint(hint);e.setTextSize(15);e.setTextColor(Color.parseColor(INK));e.setHintTextColor(Color.rgb(145,145,137));e.setPadding(dp(13),dp(11),dp(13),dp(11));e.setBackground(roundBackground("#FFFEFA"));if(password)e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);return e;}
    private Button button(String title,boolean primary){Button b=new Button(this);b.setText(title);b.setAllCaps(false);b.setTextSize(13);b.setTextColor(primary?Color.WHITE:Color.parseColor(INK));b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);b.setBackground(roundBackground(primary?GREEN:"#EAE8E1"));return b;}
    private android.graphics.drawable.GradientDrawable roundBackground(String color){android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();d.setColor(Color.parseColor(color));d.setCornerRadius(dp(7));d.setStroke(dp(1),Color.parseColor(color.equals(GREEN)?GREEN:"#E0DDD5"));return d;}
    private LinearLayout.LayoutParams fullWidth(){return new LinearLayout.LayoutParams(-1,dp(50));}
    private int dp(float value){return (int)(value*getResources().getDisplayMetrics().density+.5f);}

    private final class NoteAdapter extends BaseAdapter {
        @Override public int getCount(){return visibleNotes.size();}
        @Override public Object getItem(int p){return visibleNotes.get(p);}
        @Override public long getItemId(int p){return p;}
        @Override public View getView(int position,View convert,android.view.ViewGroup parent){LinearLayout cell=convert instanceof LinearLayout?(LinearLayout)convert:column();cell.setPadding(dp(8),dp(12),dp(8),dp(12));if(!(convert instanceof LinearLayout)){TextView title=text("",17,INK,Typeface.NORMAL);title.setTypeface(Typeface.SERIF);title.setTag("title");cell.addView(title);TextView preview=text("",12,MUTED,Typeface.NORMAL);preview.setMaxLines(2);preview.setTag("preview");LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(5);cell.addView(preview,p);TextView date=text("",10,MUTED,Typeface.NORMAL);date.setTag("date");p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(6);cell.addView(date,p);}NoteSummary note=visibleNotes.get(position);((TextView)cell.getChildAt(0)).setText(note.title==null||note.title.isEmpty()?"Untitled note":note.title);((TextView)cell.getChildAt(1)).setText(note.preview==null?"":note.preview);((TextView)cell.getChildAt(2)).setText(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(note.updated))+(note.sourceName==null||note.sourceName.isEmpty()?"":"   ·   IMPORTED"));return cell;}
    }

    private static final class NoteSummary {
        String id,title,preview,sourceName,mime;long updated;
    }

    private static final class Note {
        String id,title,text,sourceName,mime,original;long created,updated;boolean attachmentOnly;
        JSONObject toJson()throws JSONException{JSONObject j=new JSONObject();j.put("title",title);j.put("text",text);j.put("sourceName",sourceName);j.put("mime",mime);j.put("original",original);j.put("created",created);j.put("attachmentOnly",attachmentOnly);return j;}
        static Note fromJson(String id,long updated,String json)throws JSONException{JSONObject j=new JSONObject(json);Note n=new Note();n.id=id;n.title=j.optString("title","");n.text=j.optString("text","");n.sourceName=j.optString("sourceName","");n.mime=j.optString("mime","application/octet-stream");n.original=j.optString("original",null);n.created=j.optLong("created",updated);n.updated=updated;n.attachmentOnly=j.optBoolean("attachmentOnly",false);return n;}
    }
    private static final class Encrypted {final byte[] iv,ciphertext;Encrypted(byte[] i,byte[] c){iv=i;ciphertext=c;}}
    private static final class EncryptedRow {final String id;final long updated;final Encrypted data;EncryptedRow(String i,long u,Encrypted d){id=i;updated=u;data=d;}}

    private final class Database extends SQLiteOpenHelper {
        Database(Context c){super(c,"diary-private.db",null,1,db->{
            // Never delete the notebook automatically on a SQLite corruption report.
            android.util.Log.e("Diary","Database reported corruption; preserving file");
        });}
        @Override public void onCreate(SQLiteDatabase db){db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, updated INTEGER NOT NULL, iv BLOB NOT NULL, ciphertext BLOB NOT NULL)");}
        @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){}
        void write(Note note,SecretKey secret){try{writeEncrypted(note.id,note.updated,encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),secret));}catch(Exception e){runOnUiThread(()->Toast.makeText(DiaryActivity.this,"Could not save note",Toast.LENGTH_LONG).show());}}
        void writeEncrypted(String id,long updated,Encrypted encrypted){SQLiteDatabase db=getWritableDatabase();ContentValues values=new ContentValues();values.put("id",id);values.put("updated",updated);values.put("iv",encrypted.iv);values.put("ciphertext",encrypted.ciphertext);if(db.insertWithOnConflict("notes",null,values,SQLiteDatabase.CONFLICT_REPLACE)<0)throw new IllegalStateException("SQLite did not save the note");}
        // Keep ciphertext blobs below Android's CursorWindow limit. No database
        // schema, key, or stored row is changed by these read operations.
        Encrypted readEncryptedById(String id) {
            SQLiteDatabase db=getReadableDatabase();
            byte[] iv; int length;
            try(Cursor c=db.rawQuery("SELECT iv,length(ciphertext) FROM notes WHERE id=?",new String[]{id})) {
                if(!c.moveToFirst())return null;
                iv=c.getBlob(0); length=c.getInt(1);
            }
            if(length<16 || length>128*1024*1024)throw new IllegalStateException("Unsupported encrypted row size");
            byte[] ciphertext=new byte[length];
            final int chunk=256*1024;
            for(int offset=0;offset<length;offset+=chunk) {
                int size=Math.min(chunk,length-offset);
                try(Cursor c=db.rawQuery("SELECT substr(ciphertext,?,?) FROM notes WHERE id=?",
                        new String[]{String.valueOf(offset+1),String.valueOf(size),id})) {
                    if(!c.moveToFirst())throw new IllegalStateException("Missing encrypted row");
                    byte[] part=c.getBlob(0);
                    if(part==null || part.length!=size)throw new IllegalStateException("Incomplete encrypted row");
                    System.arraycopy(part,0,ciphertext,offset,size);
                }
            }
            return new Encrypted(iv,ciphertext);
        }
        Note readById(String id,SecretKey secret){
            if(secret==null)return null;
            try {
                Encrypted e=readEncryptedById(id);
                if(e==null)return null;
                long updated;
                try(Cursor c=getReadableDatabase().rawQuery("SELECT updated FROM notes WHERE id=?",new String[]{id})) {
                    if(!c.moveToFirst())return null;
                    updated=c.getLong(0);
                }
                Note note=Note.fromJson(id,updated,new String(decrypt(e,secret),StandardCharsets.UTF_8));
                normalizeImportedNote(note); // View-only normalization; stored row is unchanged.
                return note;
            }catch(Exception | OutOfMemoryError e){android.util.Log.w("Diary","Could not read note; row preserved",e);return null;}
        }
        // Read only bounded prefixes of JSON strings for the home screen.
        // Imported originals can be large base64 strings and are skipped.
        private int nextNonSpace(java.io.PushbackReader r)throws java.io.IOException {
            int c; do {c=r.read();}while(c>=0 && Character.isWhitespace(c)); return c;
        }
        private String jsonString(java.io.PushbackReader r,int limit)throws java.io.IOException {
            StringBuilder b=new StringBuilder(); int c;
            while((c=r.read())!=-1) {
                if(c=='"')return b.toString();
                if(c=='\\') {
                    c=r.read();
                    switch(c) {
                        case '"': case '\\': case '/': break;
                        case 'b': c='\b';break;
                        case 'f': c='\f';break;
                        case 'n': c='\n';break;
                        case 'r': c='\r';break;
                        case 't': c='\t';break;
                        case 'u':
                            int value=0;
                            for(int i=0;i<4;i++){int digit=Character.digit(r.read(),16);if(digit<0)throw new java.io.IOException("Invalid escape");value=(value<<4)|digit;}
                            c=value;break;
                        default: throw new java.io.IOException("Invalid escape");
                    }
                }
                if(b.length()<limit)b.append((char)c);
            }
            throw new java.io.IOException("Unterminated string");
        }
        private NoteSummary summarize(String id,long updated,byte[] plain)throws Exception {
            NoteSummary item=new NoteSummary();item.id=id;item.updated=updated;
            try(java.io.PushbackReader r=new java.io.PushbackReader(new java.io.InputStreamReader(
                    new java.io.ByteArrayInputStream(plain),StandardCharsets.UTF_8),1)) {
                if(nextNonSpace(r)!='{')throw new java.io.IOException("Invalid note");
                int c;
                while((c=nextNonSpace(r))!='}' && c!=-1) {
                    if(c==',')c=nextNonSpace(r);
                    if(c!='"')throw new java.io.IOException("Invalid field");
                    String name=jsonString(r,100);
                    if(nextNonSpace(r)!=':')throw new java.io.IOException("Invalid field");
                    c=nextNonSpace(r);
                    if(c=='"') {
                        int limit=name.equals("text")?400:(name.equals("title")||name.equals("sourceName")||name.equals("mime")?500:0);
                        String value=jsonString(r,limit);
                        switch(name){case "title":item.title=value;break;case "text":item.preview=value;break;
                            case "sourceName":item.sourceName=value;break;case "mime":item.mime=value;break;}
                    } else {
                        // Note JSON contains only scalar values.
                        while(c!=-1 && c!=',' && c!='}')c=r.read();
                        if(c!=-1)r.unread(c);
                    }
                }
            }
            return item;
        }
        ArrayList<NoteSummary> readSummaries(SecretKey secret, java.util.function.Consumer<ArrayList<NoteSummary>> progress){
            ArrayList<NoteSummary> out=new ArrayList<>();if(secret==null)return out;
            try(Cursor c=getReadableDatabase().rawQuery("SELECT id,updated FROM notes ORDER BY updated DESC",null)){
                while(c.moveToNext()){
                    String id=c.getString(0);long updated=c.getLong(1);
                    try{
                        Encrypted e=readEncryptedById(id);
                        if(e==null)throw new IllegalStateException("Missing row");
                        out.add(summarize(id,updated,decrypt(e,secret)));
                    }catch(Exception | OutOfMemoryError e){
                        android.util.Log.w("Diary","Could not preview note; row preserved",e);
                        NoteSummary fallback=new NoteSummary();fallback.id=id;fallback.updated=updated;
                        fallback.title="Encrypted note";fallback.preview="Preview unavailable. Tap to try opening.";
                        out.add(fallback);
                    }
                    if(out.size()==1 || out.size()%50==0) {
                        int from=out.size()==1?0:(out.size()==50?1:out.size()-50);
                        progress.accept(new ArrayList<>(out.subList(from,out.size())));
                    }
                }
            }
            return out;
        }
        ArrayList<Note> readAll(SecretKey secret){
            if(secret==null)throw new IllegalStateException("No device key");
            ArrayList<Note> out=new ArrayList<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT id FROM notes",null)){
                while(c.moveToNext()){
                    Note note=readById(c.getString(0),secret);
                    if(note==null)throw new IllegalStateException("A note could not be read; backup stopped");
                    out.add(note);
                }
            }
            return out;
        }
        void convertLegacyRows(SecretKey oldKey,SecretKey newKey) throws Exception {
            SQLiteDatabase db=getWritableDatabase();
            ArrayList<String> ids=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT id FROM notes",null)){while(c.moveToNext())ids.add(c.getString(0));}
            db.beginTransaction();
            try {
                for(String id:ids) {
                    Encrypted row=readEncryptedById(id);
                    if(row==null)throw new IllegalStateException("Missing note");
                    byte[] plain;
                    try {plain=decrypt(row,oldKey);}
                    catch(Exception oldFailure) {
                        // A previous conversion may have committed before preferences were updated.
                        decrypt(row,newKey);
                        continue;
                    }
                    long updated;
                    try(Cursor c=db.rawQuery("SELECT updated FROM notes WHERE id=?",new String[]{id})){
                        if(!c.moveToFirst())throw new IllegalStateException("Missing note");
                        updated=c.getLong(0);
                    }
                    writeEncrypted(id,updated,encrypt(plain,newKey));
                }
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        }
        ArrayList<EncryptedRow> rawRows(){ArrayList<EncryptedRow> out=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT id,updated,iv,ciphertext FROM notes",null)){while(c.moveToNext())out.add(new EncryptedRow(c.getString(0),c.getLong(1),new Encrypted(c.getBlob(2),c.getBlob(3))));}return out;}
        void delete(String id){getWritableDatabase().delete("notes","id=?",new String[]{id});}
        int count(){try(Cursor c=getReadableDatabase().rawQuery("SELECT COUNT(*) FROM notes",null)){return c.moveToFirst()?c.getInt(0):0;}}
    }
}
