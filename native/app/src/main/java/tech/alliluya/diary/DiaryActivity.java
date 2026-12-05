package tech.alliluya.diary;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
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
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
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
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

public final class DiaryActivity extends Activity {
    private static final int REQ_FILES = 41;
    private static final int REQ_FOLDER = 42;
    private static final int REQ_BACKUP_SAVE = 43;
    private static final int REQ_BACKUP_OPEN = 44;
    private static final int REQ_ORIGINAL_SAVE = 45;
    private static final int KDF_ROUNDS = 310000;
    private static final int MAX_FILE_BYTES = 30 * 1024 * 1024;
    private static final String PREFS = "diary_private_v1";
    private static final String GREEN = "#315B46";
    private static final String INK = "#262923";
    private static final String MUTED = "#777A72";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<Note> notes = new ArrayList<>();
    private final ArrayList<Note> visibleNotes = new ArrayList<>();
    private Database database;
    private SharedPreferences preferences;
    private SecretKeySpec key;
    private LinearLayout root;
    private Note selected;
    private EditText titleInput;
    private EditText bodyInput;
    private TextView saveLabel;
    private TextView countLabel;
    private EditText searchInput;
    private NoteAdapter adapter;
    private Runnable saveRunnable;
    private Runnable autoLockRunnable;
    private Runnable backgroundLockRunnable;
    private ProgressDialog progressDialog;
    private Uri pendingOriginalUri;
    private byte[] pendingOriginalBytes;
    private String pendingOriginalName;
    private String pendingOriginalMime;
    private boolean isLocked = true;
    private boolean awaitingPicker = false;
    private long lastInteraction = System.currentTimeMillis();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.rgb(244, 241, 235));
        getWindow().setNavigationBarColor(Color.rgb(244, 241, 235));
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        database = new Database(this);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (preferences.contains("salt")) showGate(false); else showGate(true);
    }

    @Override public void onUserInteraction() {
        super.onUserInteraction();
        lastInteraction = System.currentTimeMillis();
        scheduleAutoLock();
    }

    @Override protected void onPause() {
        super.onPause();
        if (!isLocked && !awaitingPicker) {
            handler.removeCallbacks(backgroundLockRunnable);
            backgroundLockRunnable = () -> { if (System.currentTimeMillis() - lastInteraction >= 2 * 60 * 1000L) lockNotebook(); };
            handler.postDelayed(backgroundLockRunnable, 2 * 60 * 1000L);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (awaitingPicker) { handler.removeCallbacks(backgroundLockRunnable); return; }
        handler.removeCallbacks(backgroundLockRunnable);
        if (!isLocked && System.currentTimeMillis() - lastInteraction >= 10 * 60 * 1000L) lockNotebook();
    }

    @Override public void onBackPressed() {
        if (!isLocked && selected != null) { saveSelected(); showHome(); }
        else super.onBackPressed();
    }

    private void showGate(boolean create) {
        isLocked = true; key = null; selected = null;
        root = baseLayout();
        LinearLayout page = column(); page.setPadding(dp(28), dp(45), dp(28), dp(34));
        root.addView(page, new LinearLayout.LayoutParams(-1, -1));
        TextView badge = text("d.", 19, Color.WHITE, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER); badge.setBackground(roundBackground(GREEN));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(42), dp(42)); badgeLp.bottomMargin = dp(28); page.addView(badge, badgeLp);
        page.addView(label("YOUR PRIVATE NOTEBOOK", 10, MUTED, Typeface.BOLD));
        TextView heading = text(create ? "A quiet place\nfor your notes." : "Welcome\nback.", 38, INK, Typeface.NORMAL);
        heading.setTypeface(Typeface.SERIF, Typeface.NORMAL); heading.setPadding(0, dp(18), 0, dp(12)); page.addView(heading);
        TextView copy = text(create ? "Encrypted on this phone. No account, no cloud, no audience." : "Your notebook is locked. Enter your passphrase to open it.", 14, MUTED, Typeface.NORMAL);
        copy.setPadding(0, 0, 0, dp(27)); page.addView(copy);
        page.addView(label(create ? "Create a passphrase" : "Passphrase", 12, INK, Typeface.BOLD));
        EditText password = edit("At least 10 characters", true); LinearLayout.LayoutParams fieldLp = fullWidth(); fieldLp.topMargin = dp(8); fieldLp.bottomMargin = dp(12); page.addView(password, fieldLp);
        EditText confirmation = null;
        if (create) {
            page.addView(label("Repeat passphrase", 12, INK, Typeface.BOLD));
            confirmation = edit("Repeat passphrase", true); LinearLayout.LayoutParams cLp = fullWidth(); cLp.topMargin = dp(8); cLp.bottomMargin = dp(14); page.addView(confirmation, cLp);
        }
        final EditText confirmField = confirmation;
        TextView error = text("", 12, Color.rgb(156, 77, 69), Typeface.NORMAL); LinearLayout.LayoutParams errorLp = fullWidth(); errorLp.bottomMargin = dp(5); page.addView(error, errorLp);
        Button submit = button(create ? "Create private notebook" : "Unlock notebook", true); page.addView(submit, fullWidth());
        submit.setOnClickListener(v -> {
            String pass = password.getText().toString();
            try {
                if (create) {
                    if (pass.length() < 10) throw new Exception("Use at least 10 characters.");
                    if (confirmField == null || !pass.equals(confirmField.getText().toString())) throw new Exception("Those passphrases do not match.");
                    createVault(pass);
                } else unlockVault(pass);
                password.setText(""); if (confirmField != null) confirmField.setText("");
                showHome();
            } catch (Exception e) { error.setText(create ? (e.getMessage() == null ? "Unable to create the notebook." : e.getMessage()) : "That passphrase did not unlock this notebook."); }
        });
        TextView warning = text(create ? "Your passphrase cannot be reset. If you lose it, your notes cannot be decrypted. Keep it safe." : "Your passphrase is never saved. Notes remain encrypted on this phone.", 11, MUTED, Typeface.NORMAL);
        warning.setPadding(0, dp(16), 0, dp(5)); page.addView(warning);
        if (create) {
            Button restore = button("Restore an encrypted backup", false); page.addView(restore, fullWidth());
            restore.setOnClickListener(v -> openBackup());
        }
    }

    private void showHome() {
        isLocked = false; selected = null; scheduleAutoLock();
        notes.clear(); notes.addAll(database.readAll(key));
        root = baseLayout();
        LinearLayout page = column(); page.setPadding(dp(20), dp(20), dp(20), dp(10)); root.addView(page, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout header = row(); header.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = text("Diary", 30, INK, Typeface.NORMAL); logo.setTypeface(Typeface.SERIF, Typeface.NORMAL); header.addView(logo, new LinearLayout.LayoutParams(0, -2, 1));
        Button lock = button("Lock", false); header.addView(lock); lock.setOnClickListener(v -> lockNotebook()); page.addView(header);
        page.addView(label("ENCRYPTED · THIS DEVICE ONLY", 10, MUTED, Typeface.BOLD));
        countLabel = text(notes.size() + (notes.size() == 1 ? " note" : " notes"), 12, MUTED, Typeface.NORMAL); countLabel.setPadding(0, dp(9), 0, dp(15)); page.addView(countLabel);
        searchInput = edit("Search your notes", false); page.addView(searchInput, fullWidth());
        LinearLayout buttons = row(); buttons.setPadding(0, dp(10), 0, dp(10));
        Button add = button("New note", true); Button importFiles = button("Import files", false); Button importFolder = button("Import folder", false);
        buttons.addView(add, new LinearLayout.LayoutParams(0, dp(46), 1)); LinearLayout.LayoutParams b2=new LinearLayout.LayoutParams(0,dp(46),1);b2.leftMargin=dp(6);buttons.addView(importFiles,b2);LinearLayout.LayoutParams b3=new LinearLayout.LayoutParams(0,dp(46),1);b3.leftMargin=dp(6);buttons.addView(importFolder,b3); page.addView(buttons);
        LinearLayout utility = row(); Button backup=button("Encrypted backup",false);utility.addView(backup,new LinearLayout.LayoutParams(-1,dp(38),1));page.addView(utility);
        ListView list = new ListView(this); list.setDividerHeight(dp(1)); list.setDivider(new android.graphics.drawable.ColorDrawable(Color.rgb(229,225,216))); list.setCacheColorHint(Color.TRANSPARENT); list.setBackgroundColor(Color.TRANSPARENT);
        adapter = new NoteAdapter(); list.setAdapter(adapter);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, 0, 1); listLp.topMargin=dp(12); page.addView(list,listLp);
        list.setOnItemClickListener((parent,view,position,id)->openEditor(visibleNotes.get(position)));
        add.setOnClickListener(v -> { Note note=new Note();note.id=UUID.randomUUID().toString();note.created=System.currentTimeMillis();note.updated=note.created;note.title="";note.text="";notes.add(0,note);database.write(note,key);openEditor(note); });
        importFiles.setOnClickListener(v -> { Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("*/*");intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);launchPicker(intent,REQ_FILES); });
        importFolder.setOnClickListener(v -> { Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);launchPicker(intent,REQ_FOLDER); });
        backup.setOnClickListener(v -> saveBackup());
        searchInput.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){refreshVisible();}public void afterTextChanged(Editable e){}});
        refreshVisible();
    }

    private void openEditor(Note note) {
        saveSelected(); selected=note; root=baseLayout();
        LinearLayout page=column();page.setPadding(dp(20),dp(18),dp(20),dp(14));root.addView(page,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout bar=row();bar.setGravity(Gravity.CENTER_VERTICAL);Button back=button("‹  Notes",false);bar.addView(back,new LinearLayout.LayoutParams(0,dp(42),1));Button delete=button("Delete",false);bar.addView(delete);page.addView(bar);
        TextView metadata=label((note.sourceName==null||note.sourceName.isEmpty()?"PRIVATE NOTE":"IMPORTED · "+note.sourceName)+"   ·   "+DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(note.updated)),10,MUTED,Typeface.NORMAL);metadata.setPadding(0,dp(11),0,dp(8));page.addView(metadata);
        titleInput=edit("Untitled note",false);titleInput.setTextSize(26);titleInput.setTypeface(Typeface.SERIF,Typeface.NORMAL);titleInput.setSingleLine(false);titleInput.setText(note.title==null?"":note.title);page.addView(titleInput,fullWidth());
        bodyInput=edit(note.attachmentOnly?"This file is saved as an encrypted attachment.":"Start writing…",false);bodyInput.setGravity(Gravity.TOP|Gravity.START);bodyInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);bodyInput.setTypeface(Typeface.SERIF);bodyInput.setTextSize(16);bodyInput.setPadding(dp(2),dp(15),dp(2),dp(15));bodyInput.setMinLines(10);bodyInput.setText(note.text==null?"":note.text);bodyInput.setEnabled(!note.attachmentOnly);LinearLayout.LayoutParams bodyLp=new LinearLayout.LayoutParams(-1,0,1);bodyLp.topMargin=dp(8);page.addView(bodyInput,bodyLp);
        LinearLayout footer=row();footer.setGravity(Gravity.CENTER_VERTICAL);saveLabel=text("Saved on this device",10,MUTED,Typeface.NORMAL);footer.addView(saveLabel,new LinearLayout.LayoutParams(0,-2,1));Button original=button("Download original",false);original.setVisibility(note.original==null?View.GONE:View.VISIBLE);footer.addView(original);page.addView(footer);
        back.setOnClickListener(v->{saveSelected();showHome();});delete.setOnClickListener(v->confirmDelete(note));original.setOnClickListener(v->saveOriginal(note));
        TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){if(selected==null)return;selected.title=titleInput.getText().toString();selected.text=bodyInput.getText().toString();selected.updated=System.currentTimeMillis();saveLabel.setText("Saving…");if(saveRunnable!=null)handler.removeCallbacks(saveRunnable);saveRunnable=()->{if(selected!=null&&selected.id.equals(note.id)){database.write(selected,key);saveLabel.setText("Saved on this device");}};handler.postDelayed(saveRunnable,650);}public void afterTextChanged(Editable e){}};
        titleInput.addTextChangedListener(watcher);bodyInput.addTextChangedListener(watcher);titleInput.setSelection(titleInput.length());scheduleAutoLock();
    }

    private void saveSelected() {
        if(saveRunnable!=null)handler.removeCallbacks(saveRunnable);
        if(selected!=null&&key!=null){if(titleInput!=null&&bodyInput!=null&&!selected.attachmentOnly){selected.title=titleInput.getText().toString();selected.text=bodyInput.getText().toString();}selected.updated=System.currentTimeMillis();database.write(selected,key);}
        saveRunnable=null;
    }

    private void confirmDelete(Note note) {
        new AlertDialog.Builder(this).setTitle("Delete this note?").setMessage("It will be removed from this phone. This cannot be undone.").setNegativeButton("Keep",null).setPositiveButton("Delete",(d,w)->{database.delete(note.id);notes.remove(note);selected=null;showHome();}).show();
    }

    private void refreshVisible() {
        if(adapter==null)return;visibleNotes.clear();String q=searchInput==null?"":searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        for(Note note:notes){String hay=((note.title==null?"":note.title)+" "+(note.text==null?"":note.text)).toLowerCase(Locale.ROOT);if(q.isEmpty()||hay.contains(q))visibleNotes.add(note);}
        visibleNotes.sort((a,b)->Long.compare(b.updated,a.updated));adapter.notifyDataSetChanged();if(countLabel!=null)countLabel.setText(notes.size()+ (notes.size()==1?" note":" notes")+" · stored only on this phone");
    }

    private void importUris(List<Uri> uris) {
        if(uris.isEmpty())return;SecretKeySpec importKey=key;progressDialog=new ProgressDialog(this);progressDialog.setTitle("Importing privately");progressDialog.setMessage("Encrypting files on this phone…");progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progressDialog.setMax(uris.size());progressDialog.setProgress(0);progressDialog.setCancelable(false);progressDialog.show();
        worker.execute(()->{int success=0,failed=0,index=0;for(Uri uri:uris){try{Note note=readFile(uri);Encrypted encrypted=encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),importKey);database.writeEncrypted(note.id,note.updated,encrypted);success++;}catch(Exception e){failed++;}index++;final int current=index;runOnUiThread(()->{if(progressDialog!=null)progressDialog.setProgress(current);});}final int good=success,bad=failed;runOnUiThread(()->{if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}if(key==importKey){notes.clear();notes.addAll(database.readAll(key));refreshVisible();Toast.makeText(this,good+" files imported"+(bad>0?" · "+bad+" failed":""),Toast.LENGTH_LONG).show();}});});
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

    private void saveBackup() {
        try{JSONObject backup=new JSONObject();backup.put("format","diary-encrypted-backup");backup.put("version",1);backup.put("created",System.currentTimeMillis());backup.put("salt",preferences.getString("salt",""));backup.put("verifierIv",preferences.getString("verifierIv",""));backup.put("verifierCipher",preferences.getString("verifierCipher",""));JSONArray records=new JSONArray();for(EncryptedRow row:database.rawRows()){JSONObject item=new JSONObject();item.put("id",row.id);item.put("updated",row.updated);item.put("iv",Base64.encodeToString(row.data.iv,Base64.NO_WRAP));item.put("ciphertext",Base64.encodeToString(row.data.ciphertext,Base64.NO_WRAP));records.put(item);}backup.put("records",records);Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/json");intent.putExtra(Intent.EXTRA_TITLE,"diary-encrypted-backup.json");pendingBackup=backup.toString().getBytes(StandardCharsets.UTF_8);launchPicker(intent,REQ_BACKUP_SAVE);}catch(Exception e){Toast.makeText(this,"Could not prepare backup",Toast.LENGTH_LONG).show();}
    }
    private byte[] pendingBackup;

    private void openBackup() {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("application/json");launchPicker(intent,REQ_BACKUP_OPEN);}

    private void launchPicker(Intent intent,int requestCode){awaitingPicker=true;handler.removeCallbacks(autoLockRunnable);startActivityForResult(intent,requestCode);}

    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);awaitingPicker=false;lastInteraction=System.currentTimeMillis();if(!isLocked)scheduleAutoLock();if(result!=RESULT_OK||data==null||data.getData()==null&&data.getClipData()==null)return;Uri uri=data.getData();if(request==REQ_FILES){ArrayList<Uri> files=new ArrayList<>();if(data.getClipData()!=null){for(int i=0;i<data.getClipData().getItemCount();i++)files.add(data.getClipData().getItemAt(i).getUri());}else if(uri!=null)files.add(uri);importUris(files);}else if(request==REQ_FOLDER&&uri!=null)importFolder(uri);else if(request==REQ_BACKUP_OPEN&&uri!=null)restoreBackup(uri);else if(request==REQ_BACKUP_SAVE&&uri!=null)writeBytes(uri,pendingBackup);else if(request==REQ_ORIGINAL_SAVE&&uri!=null)writeBytes(uri,pendingOriginalBytes);}

    private void restoreBackup(Uri uri) {
        if(preferences.contains("salt")||database.count()>0){Toast.makeText(this,"Restore is available only in a new empty notebook.",Toast.LENGTH_LONG).show();return;}
        try {
            String raw;
            try(InputStream input=getContentResolver().openInputStream(uri)){raw=new String(readAll(input,12*1024*1024),StandardCharsets.UTF_8);}
            JSONObject backup=new JSONObject(raw);
            if(!"diary-encrypted-backup".equals(backup.optString("format"))||backup.optInt("version")!=1)throw new Exception("Not a Diary encrypted backup");
            EditText field=edit("Backup passphrase",true);
            new AlertDialog.Builder(this).setTitle("Restore encrypted backup").setMessage("Enter the passphrase used to create this backup.").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Restore",(dialog,which)->{
                String entered=field.getText().toString();
                worker.execute(()->{
                    try {
                        byte[] salt=Base64.decode(backup.getString("salt"),Base64.DEFAULT);
                        SecretKeySpec restoreKey=derive(entered,salt);
                        Encrypted verifier=new Encrypted(Base64.decode(backup.getString("verifierIv"),Base64.DEFAULT),Base64.decode(backup.getString("verifierCipher"),Base64.DEFAULT));
                        if(!"DIARY_PRIVATE_V1".equals(new String(decrypt(verifier,restoreKey),StandardCharsets.UTF_8)))throw new Exception("Wrong passphrase");
                        JSONArray rows=backup.getJSONArray("records");
                        for(int i=0;i<rows.length();i++){JSONObject item=rows.getJSONObject(i);database.writeEncrypted(item.getString("id"),item.optLong("updated",System.currentTimeMillis()),new Encrypted(Base64.decode(item.getString("iv"),Base64.DEFAULT),Base64.decode(item.getString("ciphertext"),Base64.DEFAULT)));}
                        preferences.edit().putString("salt",backup.getString("salt")).putString("verifierIv",backup.getString("verifierIv")).putString("verifierCipher",backup.getString("verifierCipher")).apply();
                        key=restoreKey;runOnUiThread(this::showHome);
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

    private void createVault(String pass)throws Exception{byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);SecretKeySpec fresh=derive(pass,salt);Encrypted verifier=encrypt("DIARY_PRIVATE_V1".getBytes(StandardCharsets.UTF_8),fresh);preferences.edit().putString("salt",Base64.encodeToString(salt,Base64.NO_WRAP)).putString("verifierIv",Base64.encodeToString(verifier.iv,Base64.NO_WRAP)).putString("verifierCipher",Base64.encodeToString(verifier.ciphertext,Base64.NO_WRAP)).apply();key=fresh;}
    private void unlockVault(String pass)throws Exception{byte[] salt=Base64.decode(preferences.getString("salt",""),Base64.DEFAULT);SecretKeySpec candidate=derive(pass,salt);Encrypted verifier=new Encrypted(Base64.decode(preferences.getString("verifierIv",""),Base64.DEFAULT),Base64.decode(preferences.getString("verifierCipher",""),Base64.DEFAULT));if(!"DIARY_PRIVATE_V1".equals(new String(decrypt(verifier,candidate),StandardCharsets.UTF_8)))throw new Exception("That passphrase did not unlock this notebook.");key=candidate;}
    private SecretKeySpec derive(String pass,byte[] salt)throws Exception{PBEKeySpec spec=new PBEKeySpec(pass.toCharArray(),salt,KDF_ROUNDS,256);byte[] material=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();spec.clearPassword();return new SecretKeySpec(material,"AES");}
    private Encrypted encrypt(byte[] plain,SecretKeySpec secret)throws Exception{byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,secret,new GCMParameterSpec(128,iv));return new Encrypted(iv,cipher.doFinal(plain));}
    private byte[] decrypt(Encrypted encrypted,SecretKeySpec secret)throws Exception{Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,secret,new GCMParameterSpec(128,encrypted.iv));return cipher.doFinal(encrypted.ciphertext);}
    private void lockNotebook(){if(isLocked)return;saveSelected();isLocked=true;key=null;notes.clear();visibleNotes.clear();selected=null;handler.removeCallbacks(autoLockRunnable);showGate(false);}
    private void scheduleAutoLock(){handler.removeCallbacks(autoLockRunnable);autoLockRunnable=()->lockNotebook();handler.postDelayed(autoLockRunnable,10*60*1000L);}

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
        @Override public View getView(int position,View convert,android.view.ViewGroup parent){LinearLayout cell=convert instanceof LinearLayout?(LinearLayout)convert:column();cell.setPadding(dp(8),dp(12),dp(8),dp(12));if(!(convert instanceof LinearLayout)){TextView title=text("",17,INK,Typeface.NORMAL);title.setTypeface(Typeface.SERIF);title.setTag("title");cell.addView(title);TextView preview=text("",12,MUTED,Typeface.NORMAL);preview.setMaxLines(2);preview.setTag("preview");LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(5);cell.addView(preview,p);TextView date=text("",10,MUTED,Typeface.NORMAL);date.setTag("date");p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(6);cell.addView(date,p);}Note note=visibleNotes.get(position);((TextView)cell.getChildAt(0)).setText(note.title==null||note.title.isEmpty()?"Untitled note":note.title);((TextView)cell.getChildAt(1)).setText(note.text==null?"":note.text);((TextView)cell.getChildAt(2)).setText(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(note.updated))+(note.sourceName==null?"":"   ·   IMPORTED"));return cell;}
    }

    private static final class Note {
        String id,title,text,sourceName,mime,original;long created,updated;boolean attachmentOnly;
        JSONObject toJson()throws JSONException{JSONObject j=new JSONObject();j.put("title",title);j.put("text",text);j.put("sourceName",sourceName);j.put("mime",mime);j.put("original",original);j.put("created",created);j.put("attachmentOnly",attachmentOnly);return j;}
        static Note fromJson(String id,long updated,String json)throws JSONException{JSONObject j=new JSONObject(json);Note n=new Note();n.id=id;n.title=j.optString("title","");n.text=j.optString("text","");n.sourceName=j.optString("sourceName","");n.mime=j.optString("mime","application/octet-stream");n.original=j.optString("original",null);n.created=j.optLong("created",updated);n.updated=updated;n.attachmentOnly=j.optBoolean("attachmentOnly",false);return n;}
    }
    private static final class Encrypted {final byte[] iv,ciphertext;Encrypted(byte[] i,byte[] c){iv=i;ciphertext=c;}}
    private static final class EncryptedRow {final String id;final long updated;final Encrypted data;EncryptedRow(String i,long u,Encrypted d){id=i;updated=u;data=d;}}

    private final class Database extends SQLiteOpenHelper {
        Database(Context c){super(c,"diary-private.db",null,1);setWriteAheadLoggingEnabled(true);}
        @Override public void onCreate(SQLiteDatabase db){db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, updated INTEGER NOT NULL, iv BLOB NOT NULL, ciphertext BLOB NOT NULL)");}
        @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){}
        void write(Note note,SecretKeySpec secret){try{writeEncrypted(note.id,note.updated,encrypt(note.toJson().toString().getBytes(StandardCharsets.UTF_8),secret));}catch(Exception e){runOnUiThread(()->Toast.makeText(DiaryActivity.this,"Could not save note",Toast.LENGTH_LONG).show());}}
        void writeEncrypted(String id,long updated,Encrypted encrypted){SQLiteDatabase db=getWritableDatabase();ContentValues values=new ContentValues();values.put("id",id);values.put("updated",updated);values.put("iv",encrypted.iv);values.put("ciphertext",encrypted.ciphertext);db.insertWithOnConflict("notes",null,values,SQLiteDatabase.CONFLICT_REPLACE);}
        ArrayList<Note> readAll(SecretKeySpec secret){ArrayList<Note> out=new ArrayList<>();if(secret==null)return out;try(Cursor c=getReadableDatabase().rawQuery("SELECT id,updated,iv,ciphertext FROM notes",null)){while(c.moveToNext()){try{Encrypted e=new Encrypted(c.getBlob(2),c.getBlob(3));out.add(Note.fromJson(c.getString(0),c.getLong(1),new String(decrypt(e,secret),StandardCharsets.UTF_8)));}catch(Exception ignored){}}}for(Note note:out){if(normalizeImportedNote(note)){note.updated=System.currentTimeMillis();write(note,secret);}}return out;}
        ArrayList<EncryptedRow> rawRows(){ArrayList<EncryptedRow> out=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT id,updated,iv,ciphertext FROM notes",null)){while(c.moveToNext())out.add(new EncryptedRow(c.getString(0),c.getLong(1),new Encrypted(c.getBlob(2),c.getBlob(3))));}return out;}
        void delete(String id){getWritableDatabase().delete("notes","id=?",new String[]{id});}
        int count(){try(Cursor c=getReadableDatabase().rawQuery("SELECT COUNT(*) FROM notes",null)){return c.moveToFirst()?c.getInt(0):0;}}
    }
}
