package com.example.proxyclient.ui;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.Chronometer;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import com.example.proxyclient.R;
import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.databinding.ActivityMainBinding;
import com.example.proxyclient.service.ConnectionController;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.service.ConnectionState;
import com.example.proxyclient.util.SplitTunnelMode;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.Collections;
import java.util.List;

/** Navigation only. The service owns the connection across screens and activity recreation. */
final class ProxyPages {
    private static final int HOME=0, DETAIL=1, EDITOR=2, LOG=3, SETTINGS=4;
    private final MainActivity a;
    private final ActivityMainBinding b;
    private final MainViewModel vm;
    private int page;
    private String selected;
    private List<ProfileEntity> profiles=Collections.emptyList();
    private List<String> logs=Collections.emptyList();
    private ConnectionSnapshot snap=ConnectionSnapshot.idle();
    private TextView counters;
    private Chronometer timer;
    private boolean updating;
    private final java.util.ArrayList<String> order=new java.util.ArrayList<>();
    private String revealed;
    private boolean starSide;
    private final java.util.HashSet<String> fav=new java.util.HashSet<>();
    private void toggleFav(ProfileEntity p){
        if(!mutable()||find(p.id)==null)return;
        if(!fav.remove(p.id)){fav.add(p.id);order.remove(p.id);order.add(0,p.id);}
        writeOrder();show(HOME);
    }
    private boolean mutable(){return !ConnectionController.get().getCurrentSnapshot().state.isActive();}
    private void readOrder(){
        fav.addAll(a.getSharedPreferences("proxy_sort",0).getStringSet("stars",java.util.Collections.emptySet()));
        try{org.json.JSONArray list=new org.json.JSONArray(a.getSharedPreferences("proxy_sort",0).getString("order","[]"));
            for(int i=0;i<list.length();i++)order.add(list.getString(i));}
        catch(org.json.JSONException ignored){order.clear();}
    }
    private void writeOrder(){a.getSharedPreferences("proxy_sort",0).edit().putStringSet("stars",new java.util.HashSet<>(fav)).putString("order",new org.json.JSONArray(order).toString()).apply();}
    private void moveFirst(ProfileEntity p){
        if(!mutable()||find(p.id)==null)return;
        order.remove(p.id);order.add(0,p.id);writeOrder();revealed=null;show(HOME);
        b.rows.announceForAccessibility(a.getString(R.string.moved_first,p.name));
    }
    private void confirmDelete(ProfileEntity p){
        if(!mutable()||find(p.id)==null)return;
        new MaterialAlertDialogBuilder(a).setTitle(a.getString(R.string.delete_named,p.name))
            .setMessage(R.string.delete_explanation).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.delete_proxy,(dlg,w)->{if(!mutable()||find(p.id)==null)return;
                vm.deleteSavedProxy(p.id);revealed=null;fav.remove(p.id);order.remove(p.id);writeOrder();show(HOME);}).show();
    }

    ProxyPages(MainActivity a, ActivityMainBinding b, MainViewModel vm, Bundle saved) {
        this.a=a;this.b=b;this.vm=vm;readOrder();
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(a.getWindow(), false);
        androidx.core.view.WindowInsetsControllerCompat bars=androidx.core.view.WindowCompat.getInsetsController(a.getWindow(), b.getRoot());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars((a.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES);
        a.getWindow().setNavigationBarColor(ContextCompat.getColor(a,R.color.ref_nav));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(b.getRoot(),(v,insets)->{
            androidx.core.graphics.Insets safe=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()|androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            int bottom=Math.max(safe.bottom,insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom);
            v.setPadding(safe.left,0,safe.right,bottom);
            android.view.ViewGroup.LayoutParams lp=b.statusInset.getLayoutParams();
            if(lp.height!=safe.top){lp.height=safe.top;b.statusInset.setLayoutParams(lp);}
            return androidx.core.view.WindowInsetsCompat.CONSUMED;
        });
        androidx.core.view.ViewCompat.requestApplyInsets(b.getRoot());
        if(saved!=null){page=saved.getInt("ui.page");selected=saved.getString("ui.profile");
            if(page==EDITOR && vm.getDraftLiveData().getValue()==null)page=HOME;}
        b.up.setOnClickListener(v->back());
        b.edit.setOnClickListener(v->{if(page==LOG){b.primary.performClick();return;}
            if(page==HOME||page==SETTINGS){android.widget.PopupMenu m=new android.widget.PopupMenu(a,b.edit);
                if(page==HOME)m.getMenu().add(R.string.profile_shortcuts).setOnMenuItemClickListener(it->{
                    new MaterialAlertDialogBuilder(a).setTitle(R.string.profile_shortcuts).setMessage(R.string.profile_shortcuts_body)
                        .setPositiveButton(android.R.string.ok,null).show();return true;});
                m.getMenu().add(R.string.ui_importp).setEnabled(!busy()).setOnMenuItemClickListener(it->{a.onImportPressed();return true;});
                m.getMenu().add(R.string.ui_exportp).setOnMenuItemClickListener(it->{a.onExportPressed();return true;});m.show();return;}if(ready()&&!busy()){vm.enterEditMode();show(EDITOR);}});
        b.primary.setOnClickListener(v->{
            if(page==HOME){if(!busy()){vm.createNewDraft();selected=null;show(EDITOR);}}
            else if(page==DETAIL)power();
            else if(page==LOG)new MaterialAlertDialogBuilder(a).setMessage(R.string.ui_confirm)
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.ui_clear,(d,w)->ConnectionController.get().clearLogs()).show();
        });
        b.floatingConnectButton.setOnClickListener(v->{if(busy())power();else{
            ProfileDraft d=vm.getDraftLiveData().getValue();
            if(d!=null && find(d.id)!=null){selected=d.id;show(DETAIL);power();}else show(HOME);
        }});
        b.navigation.setOnItemSelectedListener(item->{
            int dest=item.getItemId()==R.id.tab_settings?SETTINGS:item.getItemId()==R.id.tab_logging?LOG:HOME;
            if(updating)return true;
            if(page==EDITOR){leaveEditor(dest);return false;}show(dest);return true;
        });
        vm.getProfiles().observe(a,v->{profiles=v==null?Collections.emptyList():v;if(page==HOME||page==DETAIL)render();});
        vm.getDraftLiveData().observe(a,v->{if(page==DETAIL||page==HOME)render();});
        vm.getLogs().observe(a,v->{logs=v==null?Collections.emptyList():v;if(page==LOG)render();});
        vm.getConnectionSnapshot().observe(a,v->{if(v==null)return;ConnectionSnapshot old=snap;snap=v;
            if(old.state!=v.state||old.connectedSinceEpochMs!=v.connectedSinceEpochMs||
                !java.util.Objects.equals(old.lastError,v.lastError)||!java.util.Objects.equals(old.detail,v.detail)
                || !java.util.Objects.equals(old.currentProfileName,v.currentProfileName))render();
            else bytes();
        });
        render();
    }
    private boolean busy(){return snap.state.isActive();}
    private ProfileEntity find(String id){for(ProfileEntity p:profiles)if(p.id.equals(id))return p;return null;}
    private boolean ready(){ProfileDraft d=vm.getDraftLiveData().getValue();return d!=null&&d.id.equals(selected)&&find(selected)!=null;}
    private void power(){ConnectionState actual=ConnectionController.get().getCurrentSnapshot().state;
        if(actual.canDisconnect()){a.onDisconnectPressed();return;}
        if(!actual.isActive()&&ready())a.onConnectPressed();}
    private void leaveEditor(int dest){
        new MaterialAlertDialogBuilder(a).setMessage(R.string.ui_cancel_edit).setNegativeButton(R.string.ui_keep,null)
        .setPositiveButton(R.string.ui_discard,(d,w)->vm.cancelProfileEditing(()->show(dest))).show();
    }
    void editorDone(){if(page!=EDITOR)return;ProfileDraft d=vm.getDraftLiveData().getValue();
        selected=d==null?null:d.id;show(selected==null||d.createdAtEpochMs==0&&find(selected)==null?HOME:DETAIL);}
    boolean back(){if(page==EDITOR){leaveEditor(HOME);return true;}if(page!=HOME){show(HOME);return true;}return false;}
    void save(Bundle out){out.putInt("ui.page",page);out.putString("ui.profile",selected);}
    void openOutsideProfile(String id, int port) {
        if (page == EDITOR || !mutable()) return;
        selected=id;
        show(DETAIL);
        vm.loadProfile(id, () -> { if (page == DETAIL && id.equals(selected) && mutable()) a.resumeOutsideProfile(id, port); });
    }

    private void show(int dest){revealed=null;page=dest;b.contentScroll.scrollTo(0,0);render();}
    private int dp(int n){return Math.round(n*a.getResources().getDisplayMetrics().density);}
    private void visible(View v,boolean yes){v.setVisibility(yes?View.VISIBLE:View.GONE);}
    private String t(int id){return a.getString(id);}
    private TextView line(String text,int size){TextView v=new TextView(a);v.setText(text);v.setTextSize(size);
        v.setTextColor(ContextCompat.getColor(a,R.color.ui_ink));return v;}
    private void row(String top,String bottom,Runnable action){
        LinearLayout item=new LinearLayout(a);item.setOrientation(LinearLayout.VERTICAL);item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16),dp(10),dp(16),dp(10));item.setMinimumHeight(dp(page==SETTINGS?72:54));item.setBackgroundColor(ContextCompat.getColor(a,page==SETTINGS?R.color.ui_bg:R.color.ui_row));
        TextView heading=line(top,16);heading.setTypeface(null,page==SETTINGS?Typeface.NORMAL:Typeface.BOLD);item.addView(heading);
        if(bottom!=null&&!bottom.isEmpty())item.addView(line(bottom,14));
        if(action!=null){item.setFocusable(true);item.setOnClickListener(v->action.run());}
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(1);b.rows.addView(item,lp);
    }
    private int displayedPort(ProfileEntity profile) {
        if (!busy() || !profile.name.equals(snap.currentProfileName)) return profile.port;
        android.content.SharedPreferences prefs = a.getSharedPreferences(
                com.example.proxyclient.data.SettingsRepository.PREFS, 0);
        return profile.id.equals(prefs.getString("outside_last_profile", ""))
                ? prefs.getInt("outside_last_port", profile.port) : profile.port;
    }

    private void profileRow(ProfileEntity p) {
        LinearLayout r=new LinearLayout(a);r.setGravity(Gravity.CENTER_VERTICAL);r.setMinimumHeight(dp(66));
        r.setPadding(dp(16),dp(8),dp(16),dp(8));r.setBackgroundColor(ContextCompat.getColor(a,R.color.ui_row));
        LinearLayout words=new LinearLayout(a);words.setOrientation(LinearLayout.VERTICAL);
        TextView name=line((fav.contains(p.id)?"★  ":"")+p.name,16);name.setTypeface(null,Typeface.BOLD);words.addView(name);
        LinearLayout address=new LinearLayout(a);address.setGravity(Gravity.CENTER_VERTICAL);TextView endpoint=line(p.host+":"+displayedPort(p),14);endpoint.setTextColor(ContextCompat.getColor(a,R.color.ref_secondary));endpoint.setSingleLine(true);endpoint.setEllipsize(android.text.TextUtils.TruncateAt.END);endpoint.setMaxWidth(dp(165));address.addView(endpoint);words.addView(address);r.addView(words,new LinearLayout.LayoutParams(0,-2,1));
        TextView chip=line(p.proxyType,12);chip.setTextColor(0xff16222a);chip.setPadding(dp(8),dp(3),dp(8),dp(3));
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor("HTTP".equals(p.proxyType)?0xffa8dfff:0xffffb6d3);bg.setCornerRadius(dp(10));chip.setBackground(bg);LinearLayout.LayoutParams badge=new LinearLayout.LayoutParams(-2,-2);badge.setMarginStart(dp(6));address.addView(chip,badge);r.addView(line("›",24));
        boolean locked=busy();
        if(locked){
            revealed=null;
            if(p.name.equals(snap.currentProfileName)){
                r.setBackgroundColor(ContextCompat.getColor(a,R.color.ref_tile));
                r.setFocusable(true);
                r.setOnClickListener(v->{selected=p.id;show(DETAIL);});
            } else {r.setAlpha(.57f);r.setEnabled(false);}
        }
        else{
            r.setFocusable(true);
            r.setOnClickListener(v->{if(!mutable())return;if(revealed!=null){revealed=null;render();return;}
                selected=p.id;vm.loadProfile(p.id);show(DETAIL);});
            androidx.core.view.ViewCompat.addAccessibilityAction(r,fav.contains(p.id)?"Remove favourite":"Add favourite",(v,args)->{toggleFav(p);return true;});
            r.setOnLongClickListener(v->{if(!mutable())return false;moveFirst(p);return true;});
            androidx.core.view.ViewCompat.addAccessibilityAction(r,t(R.string.move_top),(v,args)->{moveFirst(p);return true;});
            androidx.core.view.ViewCompat.addAccessibilityAction(r,t(R.string.delete_proxy),(v,args)->{confirmDelete(p);return true;});
            r.setOnTouchListener(new View.OnTouchListener(){
                float x,y;boolean horizontal,vertical;
                final int slop=android.view.ViewConfiguration.get(a).getScaledTouchSlop();
                @Override public boolean onTouch(View v,android.view.MotionEvent e){
                    float dx=e.getRawX()-x,dy=e.getRawY()-y;
                    switch(e.getActionMasked()){
                    case android.view.MotionEvent.ACTION_DOWN:
                        x=e.getRawX();y=e.getRawY();horizontal=vertical=false;return false;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if(!horizontal&&!vertical && Math.max(Math.abs(dx),Math.abs(dy))>slop){
                            horizontal=Math.abs(dx)>1.5f*Math.abs(dy);vertical=!horizontal;
                            v.cancelLongPress();
                            if(horizontal){v.getParent().requestDisallowInterceptTouchEvent(true);v.setPressed(false);}
                        }
                        if(horizontal){if(revealed==null)v.setTranslationX(Math.max(-dp(74),Math.min(dp(74),dx)));return true;}
                        return false;
                    case android.view.MotionEvent.ACTION_CANCEL:
                    case android.view.MotionEvent.ACTION_UP:
                        if(!horizontal)return false;
                        v.setPressed(false);v.setTranslationX(0);v.getParent().requestDisallowInterceptTouchEvent(false);
                        if(e.getActionMasked()==android.view.MotionEvent.ACTION_UP && Math.abs(dx)>dp(42)){
                            if(revealed==null){starSide=dx>0;revealed=p.id;}
                            else if(starSide!=(dx>0))revealed=null;
                            render();}
                        return true;
                    default:return false;
                    }
                }
            });
        }
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(1);LinearLayout tray=new LinearLayout(a);group.addView(tray,lp);
        boolean open=!locked&&p.id.equals(revealed);
        android.widget.ImageButton action=new android.widget.ImageButton(a);
        if(open){
            action.setImageResource(starSide?(fav.contains(p.id)?R.drawable.action_star_off:R.drawable.action_star):R.drawable.ref_trash);
            action.setColorFilter(-1);action.setBackgroundColor(starSide?0xff285378:0xffa32d34);
            action.setContentDescription(starSide?(fav.contains(p.id)?"Remove favourite":"Add favourite"):t(R.string.delete_proxy));
            action.setOnClickListener(v->{if(starSide)toggleFav(p);else confirmDelete(p);});
            if(starSide)tray.addView(action,new LinearLayout.LayoutParams(dp(60),-1));
        }
        tray.addView(r,new LinearLayout.LayoutParams(0,-2,1));
        if(open&&!starSide)tray.addView(action,new LinearLayout.LayoutParams(dp(60),-1));
    }
    private String copy(String s){return s==null?"":s.replace("VPN active","Proxy active").replace("VPN","system connection");}
    private void field(String label,String value){
        LinearLayout pair=new LinearLayout(a);pair.setOrientation(LinearLayout.VERTICAL);
        pair.setPadding(dp(14),dp(7),dp(14),dp(7));
        android.graphics.drawable.GradientDrawable frame=surface(R.color.ui_bg,6);
        frame.setStroke(dp(1),ContextCompat.getColor(a,R.color.ref_rule));
        pair.setBackground(frame);
        for(TextView v:new TextView[]{line(label,12),line(value,16)}){v.setTextColor(ContextCompat.getColor(a,R.color.ref_secondary));pair.addView(v);}
        pair.setAlpha(.76f);
        LinearLayout.LayoutParams previewLp=new LinearLayout.LayoutParams(-1,-2);
        previewLp.setMargins(dp(10),dp(5),dp(10),dp(5));
        group.addView(pair,previewLp);
    }
    private LinearLayout group;
    private android.graphics.drawable.GradientDrawable surface(int color,int radius){
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();
        d.setColor(ContextCompat.getColor(a,color));d.setCornerRadius(dp(radius));return d;
    }
    private void beginGroup(String title){
        section(title);
        group=new LinearLayout(a);group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(surface(R.color.ui_row,18));group.setClipToOutline(true);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(dp(14),0,dp(14),dp(2));b.rows.addView(group,lp);
    }
    private void preference(int icon,int title,String summary,Runnable action){
        if(group.getChildCount()>0){
            View divider=new View(a);divider.setBackgroundColor(ContextCompat.getColor(a,R.color.ref_rule));
            LinearLayout.LayoutParams d=new LinearLayout.LayoutParams(-1,dp(1));d.leftMargin=dp(60);group.addView(divider,d);
        }
        LinearLayout line=new LinearLayout(a);line.setGravity(Gravity.CENTER_VERTICAL);line.setMinimumHeight(dp(72));
        line.setPadding(dp(14),dp(10),dp(14),dp(10));group.addView(line);
        android.widget.ImageView mark=new android.widget.ImageView(a);mark.setImageResource(icon);
        mark.setColorFilter(ContextCompat.getColor(a,R.color.ref_accent));mark.setBackground(surface(R.color.ref_tile,10));
        mark.setPadding(dp(7),dp(7),dp(7),dp(7));line.addView(mark,new LinearLayout.LayoutParams(dp(34),dp(34)));
        LinearLayout text=new LinearLayout(a);text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams fit=new LinearLayout.LayoutParams(0,-2,1);fit.setMargins(dp(12),0,dp(8),0);line.addView(text,fit);
        TextView name=line(t(title),16);name.setTypeface(Typeface.create("sans-serif-medium",0));text.addView(name);
        TextView value=line(summary,14);value.setTextColor(ContextCompat.getColor(a,R.color.ref_secondary));text.addView(value);
        if(action!=null){line.addView(line("›",22));line.setFocusable(true);line.setOnClickListener(v->action.run());
            line.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x2280b5c9),null,null));}
        else line.setAlpha(.65f);
    }
    void refreshSettings(){if(page==SETTINGS)render();}
    private void section(String title){TextView v=line(title,14);v.setTextColor(ContextCompat.getColor(a,R.color.ref_accent));
        v.setPadding(dp(20),dp(22),dp(20),dp(5));b.rows.addView(v);}
    private void bytes(){if(counters!=null)counters.setText(t(R.string.ui_received)+": "+android.text.format.Formatter.formatShortFileSize(a,snap.rxBytes)
        +"     "+t(R.string.ui_sent)+": "+android.text.format.Formatter.formatShortFileSize(a,snap.txBytes));}
    private void render(){
        boolean editor=page==EDITOR,detail=page==DETAIL,home=page==HOME;
        if(timer!=null){timer.stop();timer=null;}visible(b.headerTimer,false);visible(b.pageTitle,true);counters=null;
        int tab=page==SETTINGS?R.id.tab_settings:page==LOG?R.id.tab_logging:R.id.tab_proxies;
        updating=true;if(b.navigation.getSelectedItemId()!=tab)b.navigation.setSelectedItemId(tab);updating=false;
        visible(b.up,detail||editor||home);b.up.setImageResource(home?R.drawable.ref_swap:R.drawable.ref_back);
        b.up.setEnabled(!home);b.up.setContentDescription(home?null:t(R.string.ui_back));
        visible(b.edit,home||page==SETTINGS||page==LOG);
        b.edit.setImageResource(page==LOG?R.drawable.ref_trash:detail?R.drawable.ref_edit:R.drawable.ref_more);
        b.edit.setContentDescription(page==LOG?t(R.string.ui_clear):detail?t(R.string.ui_edit):"Profile actions");
        b.edit.setEnabled(page==LOG?!logs.isEmpty():!detail||ready());
        b.pageTitle.setGravity(home||detail?Gravity.CENTER:Gravity.START|Gravity.CENTER_VERTICAL);
        b.pageTitle.setPadding(home||detail?0:dp(8),0,0,0);
        visible(b.contentScroll,!editor);visible(b.editorScroll,editor);
        visible(b.actionDock,home||detail);visible(b.primary,home||detail);
        b.actionDock.setBackgroundColor(ContextCompat.getColor(a,detail?R.color.ref_nav:R.color.ui_bg));
        android.widget.FrameLayout.LayoutParams lp=(android.widget.FrameLayout.LayoutParams)b.primary.getLayoutParams();
        lp.width=home?dp(188):-1;lp.gravity=Gravity.END;lp.topMargin=detail?dp(10):0;b.primary.setLayoutParams(lp);
        b.primary.setCornerRadius(dp(home?14:28));b.primary.setIconResource(home?R.drawable.ref_plus:0);
        b.primary.setIconTint(ColorStateList.valueOf(-1));b.primary.setEnabled(home?!busy():detail?(busy()?snap.state.canDisconnect():ready()):!logs.isEmpty());
        b.primary.setText(home?R.string.ui_add:page==LOG?R.string.ui_clear:snap.state==ConnectionState.DISCONNECTING?R.string.ui_stopping:busy()?R.string.ui_stop:R.string.ui_start);
        b.primary.setBackgroundTintList(ColorStateList.valueOf(!b.primary.isEnabled()?0xff52626b:detail?(busy()?0xffc13c38:0xff307e40):0xff0078b7));b.primary.setTextColor(-1);
        ProfileDraft draft=vm.getDraftLiveData().getValue();
        visible(b.floatingConnectButton,!editor&&!detail&&page!=SETTINGS&&!(home&&busy())&&(busy()||home&&draft!=null&&find(draft.id)!=null));
        b.floatingConnectButton.setEnabled(snap.state!=ConnectionState.DISCONNECTING);
        b.floatingConnectButton.setCornerRadius(dp(26));b.floatingConnectButton.setElevation(dp(5));
        b.floatingConnectButton.setIconResource(busy()?R.drawable.proxy_stop_square:R.drawable.ic_power_on);
        b.floatingConnectButton.setBackgroundTintList(ColorStateList.valueOf(busy()?0xffa53830:0xff006fa8));
        b.floatingConnectButton.setText("");b.floatingConnectButton.setContentDescription(t(busy()?R.string.ui_stop:R.string.connect));
        b.pageTitle.setText(home?"TorProxy":t(editor?(selected==null?R.string.ui_add:R.string.ui_edit):detail?R.string.ui_detail:page==LOG?R.string.ui_logging:R.string.ui_settings));
        b.rows.removeAllViews();group=null;b.rows.setPadding(0,0,0,0);
        if(editor){
            if(a.getSupportFragmentManager().findFragmentById(R.id.profileEditorContainer)==null&&!a.getSupportFragmentManager().isStateSaved())
                a.getSupportFragmentManager().beginTransaction().add(R.id.profileEditorContainer,new ProfileEditorFragment()).commitNow();
            return;
        }
        if(home){
            if(busy()){
                beginGroup(t(R.string.ui_active));
                group.setBackground(surface(R.color.ref_tile,18));
                TextView identity=line(snap.currentProfileName==null?t(R.string.ui_active):snap.currentProfileName,20);
                identity.setTypeface(null,Typeface.BOLD);identity.setPadding(dp(16),dp(12),dp(16),0);group.addView(identity);
                for (ProfileEntity profile : profiles) {
                    if (profile.name.equals(snap.currentProfileName)) {
                        TextView port=line(a.getString(R.string.session_port_value,displayedPort(profile)),14);
                        port.setPadding(dp(16),dp(4),dp(16),0);group.addView(port);break;
                    }
                }
                int status=snap.state==ConnectionState.CONNECTED?R.string.session_connected:
                        snap.state==ConnectionState.DISCONNECTING?R.string.ui_stopping:
                        snap.state==ConnectionState.RECONNECTING?R.string.session_reconnecting:
                        snap.state==ConnectionState.DEGRADED?R.string.session_needs_attention:R.string.session_connecting;
                TextView state=line(t(status),14);state.setPadding(dp(16),dp(4),dp(16),dp(8));group.addView(state);
                if(snap.connectedSinceEpochMs>0){
                    timer=new Chronometer(a);timer.setTextColor(ContextCompat.getColor(a,R.color.ui_ink));
                    timer.setPadding(dp(16),0,dp(16),dp(8));
                    timer.setBase(SystemClock.elapsedRealtime()-Math.max(0,System.currentTimeMillis()-snap.connectedSinceEpochMs));
                    group.addView(timer);timer.start();
                }
                com.google.android.material.button.MaterialButton stop=new com.google.android.material.button.MaterialButton(b.getRoot().getContext());
                stop.setText(snap.state.canDisconnect()?R.string.ui_stop:R.string.ui_stopping);
                stop.setIconResource(R.drawable.proxy_stop_square);stop.setEnabled(snap.state.canDisconnect());
                stop.setOnClickListener(v->{if(ConnectionController.get().getCurrentSnapshot().state.canDisconnect())a.onDisconnectPressed();});
                LinearLayout.LayoutParams stopLp=new LinearLayout.LayoutParams(-1,-2);stopLp.setMargins(dp(16),0,dp(16),dp(8));group.addView(stop,stopLp);
            }
            java.util.ArrayList<ProfileEntity> sorted=new java.util.ArrayList<>(profiles);
            java.util.HashMap<String,Integer> rank=new java.util.HashMap<>();
            for(int i=0;i<order.size();i++)rank.put(order.get(i),i);
            sorted.sort(java.util.Comparator.<ProfileEntity>comparingInt(p->fav.contains(p.id)?0:1).thenComparingInt(x->rank.getOrDefault(x.id,Integer.MAX_VALUE)));
            if(!sorted.isEmpty())beginGroup(a.getResources().getQuantityString(R.plurals.saved_proxy_count,sorted.size(),sorted.size()));
            for(ProfileEntity p:sorted)profileRow(p);
            if(profiles.isEmpty())row(t(R.string.ui_empty),null,null);
        }else if(detail){
            ProfileEntity p=find(selected);b.pageTitle.setText(p!=null?p.name:snap.currentProfileName!=null?snap.currentProfileName:t(R.string.ui_detail));
            if(snap.connectedSinceEpochMs>0){
                timer=b.headerTimer;timer.setVisibility(View.VISIBLE);b.pageTitle.setVisibility(View.GONE);
                timer.setBase(SystemClock.elapsedRealtime()-Math.max(0,System.currentTimeMillis()-snap.connectedSinceEpochMs));
                timer.setOnChronometerTickListener(c->{long sec=Math.max(0,SystemClock.elapsedRealtime()-c.getBase())/1000;
                    c.setText(String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",sec/3600,sec/60%60,sec%60));});timer.start();}
            if(p!=null){if(!busy()){com.google.android.material.button.MaterialButton edit=new com.google.android.material.button.MaterialButton(b.getRoot().getContext());
                edit.setText(R.string.ui_edit);edit.setIconResource(R.drawable.ref_edit);edit.setEnabled(ready());
                edit.setOnClickListener(v->{if(ready()&&!busy()){vm.enterEditMode();show(EDITOR);}});
                LinearLayout.LayoutParams el=new LinearLayout.LayoutParams(-2,-2);el.gravity=Gravity.END;el.setMarginEnd(dp(16));b.rows.addView(edit,el);}TextView hint=line(t(busy()?R.string.locked_detail:R.string.preview_detail),13);
                hint.setPadding(dp(16),dp(10),dp(16),0);b.rows.addView(hint);beginGroup(t(R.string.ui_detail));field("Profile name",p.name);field(t(R.string.ui_proto),p.proxyType);field(t(R.string.ui_server),p.host);field(busy()?t(R.string.session_port):"Port",String.valueOf(displayedPort(p)));
                field("Authentication method",t(p.authEnabled?R.string.ui_credentials:R.string.ui_none));
                if(p.authEnabled && ready()){field("Username",draft.username);field("Password","••••••••");}
                field("DNS resolver",p.dnsResolver==null||p.dnsResolver.isEmpty()?"Automatic":"proxy".equals(p.dnsResolver)?"Proxy DNS":p.dnsResolver);
                field(t(R.string.ui_scope),t(SplitTunnelMode.INCLUDE_ONLY.equals(p.splitTunnelMode)?R.string.ui_include:SplitTunnelMode.EXCLUDE_SELECTED.equals(p.splitTunnelMode)?R.string.ui_exclude:R.string.ui_app_all));}
            if(snap.lastError!=null||busy()&&snap.state!=ConnectionState.CONNECTED)row(snap.state.name().replace('_',' '),copy(snap.lastError!=null?snap.lastError:snap.detail),null);
        }else if(page==LOG){
            counters=line("",15);counters.setPadding(dp(16),dp(12),dp(16),dp(12));b.rows.addView(counters);bytes();
            if(logs.isEmpty())row(t(R.string.ui_no_log),null,null);
            for(int i=logs.size()-1;i>=Math.max(0,logs.size()-20);i--){
                String msg=copy(logs.get(i));TextView event=line(msg,14);event.setPadding(dp(16),dp(10),dp(16),dp(10));
                String lower=msg.toLowerCase(java.util.Locale.ROOT);int color=lower.contains("fail")||lower.contains("error")?0xffffd8d0:
                    lower.contains("start")||lower.contains("retry")?0xffffe29b:lower.contains("connected")||lower.contains("ready")?0xffb0d9b6:0xffdae5eb;
                event.setTextColor(0xff21363e);event.setBackgroundColor(color);LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.bottomMargin=dp(1);b.rows.addView(event,l);}
        }else{
            com.example.proxyclient.data.AppSettings prefs=vm.getSettings();
            String[] names=a.getResources().getStringArray(R.array.ui_theme_names);
            beginGroup(t(R.string.settings_appearance_group));
            preference(R.drawable.modern_theme,R.string.settings_theme_label,names[Math.max(0,Math.min(2,prefs.themeMode))],()->{
                new MaterialAlertDialogBuilder(a).setTitle(R.string.settings_theme_label).setSingleChoiceItems(names,prefs.themeMode,(dialog,w)->{
                    com.example.proxyclient.data.AppSettings fresh=vm.getSettings();fresh.themeMode=w;vm.saveSettings(fresh);dialog.dismiss();a.onSettingsApplied();}).show();});
            beginGroup(t(R.string.settings_controls_group));
            boolean wantsOverlay=a.getSharedPreferences(com.example.proxyclient.data.SettingsRepository.PREFS,0).getBoolean("outside_stop",false);
            String overlay=t(!wantsOverlay?R.string.overlay_off_summary:android.provider.Settings.canDrawOverlays(a)?R.string.overlay_on_summary:R.string.overlay_permission_summary);
            preference(R.drawable.ic_power_on,R.string.floating_control_label,overlay,a::showFloatingControl);
            preference(R.drawable.ui_settings,R.string.settings_controls_label,t(R.string.connection_control_summary),a::onSettingsPressed);
            preference(R.drawable.modern_timer,R.string.settings_auto_stop,prefs.disconnectAfterMinutes>0?
                    a.getString(R.string.stop_minutes,prefs.disconnectAfterMinutes):t(R.string.stop_off),()->{
                java.util.ArrayList<Integer> durations=new java.util.ArrayList<>(java.util.Arrays.asList(0,5,15,30,60,120));
                if(prefs.disconnectAfterMinutes>0 && !durations.contains(prefs.disconnectAfterMinutes)){
                    durations.add(prefs.disconnectAfterMinutes);java.util.Collections.sort(durations);}
                String[] labels=new String[durations.size()];
                for(int i=0;i<labels.length;i++)labels[i]=durations.get(i)==0?t(R.string.stop_off):a.getString(R.string.stop_minutes,durations.get(i));
                new MaterialAlertDialogBuilder(a).setTitle(R.string.settings_auto_stop).setSingleChoiceItems(labels,
                    durations.indexOf(Math.max(0,prefs.disconnectAfterMinutes)),(dialog,w)->{
                    com.example.proxyclient.data.AppSettings fresh=vm.getSettings();fresh.disconnectAfterMinutes=durations.get(w);
                    vm.saveSettings(fresh);dialog.dismiss();refreshSettings();}).show();});
            preference(R.drawable.ui_logging,R.string.ui_diag,t(R.string.diag_summary),a::onDiagnosePressed);
            beginGroup(t(R.string.ui_proxies));
            preference(R.drawable.modern_import,R.string.ui_importp,t(busy()?R.string.import_locked:R.string.import_note),busy()?null:a::onImportPressed);
            preference(R.drawable.modern_export,R.string.ui_exportp,t(R.string.export_note),a::onExportPressed);
            b.rows.setPadding(0,0,0,dp(14));
        }
    }
}
