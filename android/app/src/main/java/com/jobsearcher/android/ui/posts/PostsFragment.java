package com.jobsearcher.android.ui.posts;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.chip.ChipGroup;
import com.jobsearcher.android.R;
import com.jobsearcher.android.ui.fbgroups.FacebookPostsFragment;

/**
 * Bottom nav's "Posts" tab: a thin host with a small pill switch on top and one child fragment per
 * source underneath — Facebook group posts ({@link FacebookPostsFragment}, unchanged) or saved
 * LinkedIn posts ({@link LinkedinPostsFragment}). The selection survives rotation/recreation.
 */
public class PostsFragment extends Fragment {

    private static final String KEY_SOURCE_CHIP = "posts_source_chip";

    private int selectedChipId = R.id.chip_posts_facebook;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_posts, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (savedInstanceState != null) selectedChipId = savedInstanceState.getInt(KEY_SOURCE_CHIP, selectedChipId);

        ChipGroup group = view.findViewById(R.id.cg_posts_source);
        group.check(selectedChipId);
        group.setOnCheckedStateChangeListener((g, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            selectedChipId = checkedIds.get(0);
            showSource(selectedChipId);
        });
        // Re-attaching on recreation is unnecessary — the child fragment manager restores its own child.
        if (savedInstanceState == null) showSource(selectedChipId);
    }

    private void showSource(int chipId) {
        Fragment child = chipId == R.id.chip_posts_linkedin ? new LinkedinPostsFragment() : new FacebookPostsFragment();
        getChildFragmentManager().beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.posts_source_container, child)
            .commit();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_SOURCE_CHIP, selectedChipId);
    }
}
