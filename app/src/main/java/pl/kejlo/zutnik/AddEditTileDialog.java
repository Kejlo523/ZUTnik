package pl.kejlo.zutnik;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AddEditTileDialog extends DialogFragment {

    public static final String RESULT_KEY = "home_tile_editor_result";
    public static final String RESULT_TILE_JSON = "tile_json";
    private static final String ARG_TILE_JSON = "edited_tile_json";
    private static final String EDITOR_ACTION_ALBUM = "plan_album";

    private Tile tileToEdit;
    private OnTileSavedListener listener;

    public interface OnTileSavedListener {
        void onTileSaved(Tile tile);
    }

    public static AddEditTileDialog newInstance(Tile tile) {
        AddEditTileDialog dialog = new AddEditTileDialog();
        if (tile != null) {
            Bundle arguments = new Bundle();
            try {
                arguments.putString(ARG_TILE_JSON, tile.toJson().toString());
                dialog.setArguments(arguments);
            } catch (org.json.JSONException ignored) {
                dialog.tileToEdit = tile;
            }
        }
        return dialog;
    }

    public void setListener(OnTileSavedListener listener) {
        this.listener = listener;
    }

    private int selectedColor = 0; // 0 = Default

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        restoreEditedTileFromArguments();
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext());
        LayoutInflater inflater = requireActivity().getLayoutInflater();
        View view = inflater.inflate(R.layout.dialog_add_edit_tile, null);

        EditText etTitle = view.findViewById(R.id.etTitle);
        EditText etDesc = view.findViewById(R.id.etDesc);
        EditText etUrl = view.findViewById(R.id.etUrl);
        EditText etAlbumNumber = view.findViewById(R.id.etAlbumNumber);
        Spinner spinnerAction = view.findViewById(R.id.spinnerAction);
        Spinner spinnerSavedParams = view.findViewById(R.id.spinnerSavedParams);
        View containerUrl = view.findViewById(R.id.containerUrl);
        View containerSavedParams = view.findViewById(R.id.containerSavedParams);
        View containerAlbumNumber = view.findViewById(R.id.containerAlbumNumber);
        TileView tileEditorPreview = view.findViewById(R.id.tileEditorPreview);
        final Runnable[] updateTilePreview = {() -> { }};

        // Color UI
        android.widget.LinearLayout containerColors = view.findViewById(R.id.containerColors);
        View colorPreview = view.findViewById(R.id.colorPreview);
        TextView btnColorDefault = view.findViewById(R.id.btnColorDefault);
        View btnColorCustom = view.findViewById(R.id.btnColorCustom);
        View containerColorMixer = view.findViewById(R.id.containerColorMixer);
        SeekBar seekHue = view.findViewById(R.id.seekHue);
        SeekBar seekSat = view.findViewById(R.id.seekSat);
        SeekBar seekVal = view.findViewById(R.id.seekVal);

        float[] hsv = new float[] { 0f, 0f, 1f };
        int themeDefaultColor = ThemeManager.resolveColor(requireContext(), R.attr.mzCardSoft);
        android.graphics.drawable.GradientDrawable previewDrawable = new android.graphics.drawable.GradientDrawable();
        previewDrawable.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        previewDrawable.setStroke(dpToPx(1), ThemeManager.resolveColor(requireContext(), R.attr.mzBorderSoft));
        previewDrawable.setColor(themeDefaultColor);
        colorPreview.setBackground(previewDrawable);

        // Setup Colors
        int[] palette = {
                0, // Default
                0xFF8C4F55, // Red
                0xFF556C9E, // Blue
                0xFF387D70, // Green
                0xFF8A6C3D, // Amber
                0xFF765382, // Purple
                0xFF56666E, // Blue Grey
                0xFF212121, // Dark
                0xFFE0E0E0 // Light
        };

        final java.util.List<View> colorSwatches = new ArrayList<>();
        final java.util.List<Integer> colorSwatchValues = new ArrayList<>();
        final Runnable[] refreshSwatches = { () -> { } };
        refreshSwatches[0] = () -> {
            int primary = ThemeManager.resolveColor(requireContext(), R.attr.mzPrimary);
            int border = ThemeManager.resolveColor(requireContext(), R.attr.mzBorderSoft);
            for (int i = 0; i < colorSwatches.size(); i++) {
                View swatch = colorSwatches.get(i);
                int swatchColor = colorSwatchValues.get(i);
                boolean chosen = swatchColor == selectedColor;
                android.graphics.drawable.GradientDrawable drawable =
                        (android.graphics.drawable.GradientDrawable) swatch.getBackground();
                drawable.setStroke(dpToPx(chosen ? 2 : 1), chosen ? primary : border);
            }
        };

        for (int color : palette) {
            View cView = new View(requireContext());
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(dpToPx(22),
                    dpToPx(22));
            lp.setMargins(0, dpToPx(2), dpToPx(8), dpToPx(2));
            cView.setLayoutParams(lp);

            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            gd.setColor(color == 0 ? themeDefaultColor : color);
            cView.setBackground(gd);
            cView.setContentDescription(getString(color == 0
                    ? R.string.dialog_add_edit_tile_color_default
                    : R.string.dialog_add_edit_tile_label_color));

            cView.setOnClickListener(v -> {
                selectedColor = color;
                int applied = color == 0 ? themeDefaultColor : color;
                android.graphics.Color.colorToHSV(applied, hsv);
                seekHue.setProgress(Math.round(hsv[0]));
                seekSat.setProgress(Math.round(hsv[1] * 100f));
                seekVal.setProgress(Math.round(hsv[2] * 100f));
                previewDrawable.setColor(applied);
                refreshSwatches[0].run();
                updateTilePreview[0].run();
            });
            colorSwatches.add(cView);
            colorSwatchValues.add(color);
            containerColors.addView(cView);
        }
        refreshSwatches[0].run();

        btnColorDefault.setOnClickListener(v -> {
            selectedColor = 0;
            android.graphics.Color.colorToHSV(themeDefaultColor, hsv);
            seekHue.setProgress(Math.round(hsv[0]));
            seekSat.setProgress(Math.round(hsv[1] * 100f));
            seekVal.setProgress(Math.round(hsv[2] * 100f));
            previewDrawable.setColor(themeDefaultColor);
            refreshSwatches[0].run();
            updateTilePreview[0].run();
        });

        btnColorCustom.setOnClickListener(v -> {
            boolean show = containerColorMixer.getVisibility() != View.VISIBLE;
            containerColorMixer.setVisibility(show ? View.VISIBLE : View.GONE);
        });

        SeekBar.OnSeekBarChangeListener hsvListener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser)
                    return;
                hsv[0] = seekHue.getProgress();
                hsv[1] = seekSat.getProgress() / 100f;
                hsv[2] = seekVal.getProgress() / 100f;
                selectedColor = android.graphics.Color.HSVToColor(hsv);
                previewDrawable.setColor(selectedColor);
                refreshSwatches[0].run();
                updateTilePreview[0].run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        };
        seekHue.setOnSeekBarChangeListener(hsvListener);
        seekSat.setOnSeekBarChangeListener(hsvListener);
        seekVal.setOnSeekBarChangeListener(hsvListener);

        // Populate Spinner
        List<String> actionLabels = new ArrayList<>();
        List<String> actionValues = new ArrayList<>();

        // Define actions
        actionLabels.add(getString(R.string.tile_action_plan));
        actionValues.add(Tile.ACTION_PLAN);
        actionLabels.add(getString(R.string.tile_action_grades));
        actionValues.add(Tile.ACTION_GRADES);
        actionLabels.add(getString(R.string.finance_title));
        actionValues.add(Tile.ACTION_FINANCE);
        actionLabels.add(getString(R.string.tile_action_info));
        actionValues.add(Tile.ACTION_INFO);
        actionLabels.add(getString(R.string.tile_action_news));
        actionValues.add(Tile.ACTION_NEWS);
        actionLabels.add(getString(R.string.tile_action_news_latest));
        actionValues.add(Tile.ACTION_NEWS_LATEST);
        actionLabels.add(getString(R.string.tile_action_plan_search));
        actionValues.add(Tile.ACTION_PLAN_SEARCH);
        actionLabels.add(getString(R.string.tile_action_plan_album));
        actionValues.add(EDITOR_ACTION_ALBUM);
        actionLabels.add(getString(R.string.tile_action_useful));
        actionValues.add("useful"); // Mapped later
        actionLabels.add(getString(R.string.tile_action_about));
        actionValues.add("about");
        actionLabels.add(getString(R.string.tile_action_url));
        actionValues.add(Tile.ACTION_URL);

        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(), R.layout.spinner_item_dark,
                actionLabels);
        adapter.setDropDownViewResource(R.layout.spinner_dropdown_item_dark);
        spinnerAction.setAdapter(adapter);

        Tile previewTile = new Tile();
        previewTile.colSpan = 2;
        previewTile.rowSpan = 2;
        updateTilePreview[0] = () -> {
            String title = etTitle.getText() == null ? "" : etTitle.getText().toString().trim();
            String description = etDesc.getText() == null ? "" : etDesc.getText().toString().trim();
            previewTile.title = title.isEmpty()
                    ? getString(R.string.dialog_add_edit_tile_hint_title)
                    : title;
            previewTile.description = description;
            int selectedAction = spinnerAction.getSelectedItemPosition();
            previewTile.actionType = selectedAction >= 0 && selectedAction < actionValues.size()
                    ? actionValues.get(selectedAction)
                    : Tile.ACTION_PLAN;
            if (EDITOR_ACTION_ALBUM.equals(previewTile.actionType)) previewTile.actionType = Tile.ACTION_PLAN_SEARCH;
            previewTile.color = selectedColor;
            previewTile.titleResId = 0;
            previewTile.descResId = 0;
            tileEditorPreview.setTile(previewTile);
        };

        TextWatcher previewWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                updateTilePreview[0].run();
            }

            @Override
            public void afterTextChanged(Editable text) { }
        };
        etTitle.addTextChangedListener(previewWatcher);
        etDesc.addTextChangedListener(previewWatcher);

        // Load Saved Searches
        List<PlanRepository.SavedSearch> savedSearches = PlanRepository.loadSavedSearches(requireContext());
        List<String> savedLabels = new ArrayList<>();
        if (savedSearches.isEmpty()) {
            savedLabels.add(getString(R.string.dialog_add_edit_tile_spinner_empty));
        } else {
            for (PlanRepository.SavedSearch s : savedSearches) {
                savedLabels.add(s.label + " (" + s.catLabel + ": " + s.query + ")");
            }
        }
        ArrayAdapter<String> savedAdapter = new ArrayAdapter<>(requireContext(), R.layout.spinner_item_dark,
                savedLabels);
        savedAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_dark);
        spinnerSavedParams.setAdapter(savedAdapter);

        spinnerAction.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                String val = actionValues.get(position);
                containerUrl.setVisibility(Tile.ACTION_URL.equals(val) ? View.VISIBLE : View.GONE);
                containerSavedParams.setVisibility(Tile.ACTION_PLAN_SEARCH.equals(val) ? View.VISIBLE : View.GONE);
                containerAlbumNumber.setVisibility(EDITOR_ACTION_ALBUM.equals(val) ? View.VISIBLE : View.GONE);
                updateTilePreview[0].run();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        // Pre-fill if editing
        if (tileToEdit != null) {
            builder.setTitle(R.string.dialog_add_edit_tile_title_edit);

            // Resolve strings if resource IDs are present
            if (tileToEdit.titleResId != 0) {
                etTitle.setText(getString(tileToEdit.titleResId));
            } else {
                etTitle.setText(tileToEdit.title);
            }

            if (tileToEdit.descResId != 0) {
                etDesc.setText(getString(tileToEdit.descResId));
            } else {
                etDesc.setText(tileToEdit.description);
            }

            // ... (rest of setup) ...

            // Color pre-fill
            selectedColor = tileToEdit.color;
            int applied = selectedColor == 0 ? themeDefaultColor : selectedColor;
            android.graphics.Color.colorToHSV(applied, hsv);
            seekHue.setProgress(Math.round(hsv[0]));
            seekSat.setProgress(Math.round(hsv[1] * 100f));
            seekVal.setProgress(Math.round(hsv[2] * 100f));
            previewDrawable.setColor(applied);
            refreshSwatches[0].run();

            String currentType = tileToEdit.actionType;
            if (Tile.ACTION_ACTIVITY.equals(currentType) && tileToEdit.actionData != null) {
                if (tileToEdit.actionData.contains("UsefulLinksActivity"))
                    currentType = "useful";
                else if (tileToEdit.actionData.contains("AboutActivity"))
                    currentType = "about";
            }

            if (Tile.ACTION_URL.equals(currentType)) {
                etUrl.setText(tileToEdit.actionData);
            } else if (Tile.ACTION_PLAN_SEARCH.equals(currentType) && tileToEdit.actionData != null) {
                try {
                    org.json.JSONObject o = new org.json.JSONObject(tileToEdit.actionData);
                    String key = o.optString("ck");
                    String q = o.optString("q");
                    if (PlanRepository.isAlbumSearchCategory(key)) {
                        currentType = EDITOR_ACTION_ALBUM;
                        etAlbumNumber.setText(q);
                    } else {
                        for (int i = 0; i < savedSearches.size(); i++) {
                            PlanRepository.SavedSearch s = savedSearches.get(i);
                            if (s.catKey.equals(key) && s.query.equals(q)) {
                                spinnerSavedParams.setSelection(i);
                                break;
                            }
                        }
                    }
                } catch (org.json.JSONException ignored) {
                }
            }
            int selIndex = actionValues.indexOf(currentType);
            if (selIndex >= 0) spinnerAction.setSelection(selIndex);
        } else {
            builder.setTitle(R.string.dialog_add_edit_tile_title_new);
            android.graphics.Color.colorToHSV(themeDefaultColor, hsv);
            seekHue.setProgress(Math.round(hsv[0]));
            seekSat.setProgress(Math.round(hsv[1] * 100f));
            seekVal.setProgress(Math.round(hsv[2] * 100f));
            previewDrawable.setColor(themeDefaultColor);
            refreshSwatches[0].run();
        }

        updateTilePreview[0].run();

        AlertDialog dialog = builder.setView(view)
                .setPositiveButton(R.string.dialog_add_edit_tile_btn_save, null)
                .setNegativeButton(R.string.dialog_add_edit_tile_btn_cancel, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            int position = spinnerAction.getSelectedItemPosition();
            if (position == Spinner.INVALID_POSITION) return;
            String type = actionValues.get(position);
            String title = etTitle.getText().toString();
            String data = null;

            if (Tile.ACTION_URL.equals(type)) {
                data = etUrl.getText().toString();
            } else if (EDITOR_ACTION_ALBUM.equals(type)) {
                String album = etAlbumNumber.getText().toString().trim();
                if (!PlanRepository.isValidSearchAlbum(album)) {
                    etAlbumNumber.setError(getString(R.string.plan_search_invalid_album));
                    etAlbumNumber.requestFocus();
                    return;
                }
                type = Tile.ACTION_PLAN_SEARCH;
                if (title.trim().isEmpty()) title = getString(R.string.tile_action_plan_album);
                data = encodePlanSearch("album", album, album);
            } else if (Tile.ACTION_PLAN_SEARCH.equals(type)) {
                int savedPosition = spinnerSavedParams.getSelectedItemPosition();
                if (savedPosition < 0 || savedPosition >= savedSearches.size()) {
                    Toast.makeText(requireContext(), R.string.dialog_add_edit_tile_toast_no_saved_searches,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                PlanRepository.SavedSearch saved = savedSearches.get(savedPosition);
                data = encodePlanSearch(saved.catKey, saved.query, saved.label);
            } else if ("useful".equals(type)) {
                type = Tile.ACTION_ACTIVITY;
                data = "pl.kejlo.zutnik.UsefulLinksActivity";
            } else if ("about".equals(type)) {
                type = Tile.ACTION_ACTIVITY;
                data = "pl.kejlo.zutnik.AboutActivity";
            }

            Tile tile = tileToEdit;
            if (tile == null) {
                tile = new Tile();
                tile.id = System.currentTimeMillis();
                tile.colSpan = 2;
                tile.rowSpan = 2;
            }
            tile.title = title;
            tile.description = etDesc.getText().toString();
            tile.actionType = type;
            tile.actionData = data;
            tile.color = selectedColor;
            tile.titleResId = 0;
            tile.descResId = 0;
            publishResult(tile);
            dialog.dismiss();
        }));
        return dialog;
    }

    private static String encodePlanSearch(String category, String query, String label) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("ck", category);
        parameters.put("q", query);
        parameters.put("lbl", label);
        return new org.json.JSONObject(parameters).toString();
    }

    private void restoreEditedTileFromArguments() {
        if (tileToEdit != null || getArguments() == null) {
            return;
        }
        String json = getArguments().getString(ARG_TILE_JSON);
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            tileToEdit = Tile.fromJson(new org.json.JSONObject(json));
        } catch (org.json.JSONException ignored) {
        }
    }

    private void publishResult(Tile tile) {
        if (listener != null) {
            listener.onTileSaved(tile);
            return;
        }
        try {
            Bundle result = new Bundle();
            result.putString(RESULT_TILE_JSON, tile.toJson().toString());
            getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
        } catch (org.json.JSONException ignored) {
        }
    }

    private int dpToPx(int dp) {
        float d = getResources().getDisplayMetrics().density;
        return (int) (dp * d);
    }
}
