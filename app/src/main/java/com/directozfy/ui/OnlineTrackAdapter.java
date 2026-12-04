package com.directozfy.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.directozfy.R;
import com.directozfy.core.online.OnlineTrack;

import java.util.ArrayList;
import java.util.List;

/**
 * Adaptador para resultados de búsqueda musical online navegable con D-pad.
 */
public class OnlineTrackAdapter extends RecyclerView.Adapter<OnlineTrackAdapter.ViewHolder> {

    public interface OnTrackClickListener {
        void onTrackClick(int position, @NonNull OnlineTrack track);
    }

    public interface OnMoreClickListener {
        void onMoreClick(int position, @NonNull OnlineTrack track);
    }

    private final List<OnlineTrack> tracks = new ArrayList<>();
    private final OnTrackClickListener listener;
    private OnMoreClickListener moreClickListener;
    private int activePosition = -1;
    private static final int TYPE_MORE = 1;
    private boolean showMore = false;
    private boolean moreLoading = false;
    private Runnable onMore;

    /** Fila final "Ver más" (solo si el proveedor tiene más páginas). */
    public void setMore(boolean show, boolean loading, Runnable onMore) {
        boolean had = showMore;
        this.showMore = show;
        this.moreLoading = loading;
        this.onMore = onMore;
        if (had && !show) notifyItemRemoved(tracks.size());
        else if (!had && show) notifyItemInserted(tracks.size());
        else if (show) notifyItemChanged(tracks.size());
    }

    /** Añade la página siguiente sin perder la posición ni el foco. */
    public void appendTracks(@NonNull List<OnlineTrack> more) {
        int start = tracks.size();
        tracks.addAll(more);
        notifyItemRangeInserted(start, more.size());
    }

    @Override
    public int getItemViewType(int position) {
        return position >= tracks.size() ? TYPE_MORE : 0;
    }

    public OnlineTrackAdapter(@NonNull OnTrackClickListener listener) {
        this.listener = listener;
    }

    public void setOnMoreClickListener(OnMoreClickListener l) {
        this.moreClickListener = l;
    }

    /** Botón rápido (⭐ por defecto; otra acción del menú según Configuración). */
    public interface QuickButton {
        void bind(@NonNull OnlineTrack track, @NonNull android.widget.ImageButton button);
        void onClick(@NonNull OnlineTrack track, @NonNull android.widget.ImageButton button);
    }

    private QuickButton quick;

    public void setQuickButton(QuickButton q) {
        this.quick = q;
    }

    /** Vuelve a pintar el botón rápido de las filas visibles, sin re-enlazarlas. */
    public void refreshButtons(@NonNull RecyclerView list) {
        if (quick == null) return;
        for (int i = 0; i < list.getChildCount(); i++) {
            RecyclerView.ViewHolder h = list.getChildViewHolder(list.getChildAt(i));
            if (!(h instanceof ViewHolder) || ((ViewHolder) h).favoriteButton == null) continue;
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= tracks.size()) continue;
            quick.bind(tracks.get(pos), ((ViewHolder) h).favoriteButton);
        }
    }

    public void setTracks(List<OnlineTrack> newTracks) {
        tracks.clear();
        showMore = false;
        if (newTracks != null) {
            tracks.addAll(newTracks);
        }
        activePosition = -1;
        notifyDataSetChanged();
    }

    public void setActivePosition(int position) {
        if (activePosition == position) {
            return;
        }
        int old = activePosition;
        activePosition = position;
        if (old >= 0 && old < tracks.size()) notifyItemChanged(old);
        if (activePosition >= 0 && activePosition < tracks.size()) notifyItemChanged(activePosition);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_MORE) {
            View more = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_player_list, parent, false);
            ((TextView) more).setGravity(android.view.Gravity.CENTER);
            return new ViewHolder(more);
        }
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_online_track, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        if (getItemViewType(position) == TYPE_MORE) {
            ((TextView) holder.itemView).setText(moreLoading
                    ? R.string.online_more_loading : R.string.online_more);
            holder.itemView.setOnClickListener(v -> {
                if (!moreLoading && onMore != null) onMore.run();
            });
            return;
        }
        OnlineTrack track = tracks.get(position);
        if (holder.index != null) holder.index.setText(String.valueOf(position + 1));
        String[] ta = com.directozfy.model.Song.splitOnline(track.title, track.artistOrChannel);
        holder.title.setText(ta[0]);
        holder.subtitle.setText(track.providerName.isEmpty() ? ta[1]
                : ta[1].isEmpty() ? track.providerName : ta[1] + "  ·  " + track.providerName);
        holder.duration.setText(track.formatDuration());
        ThumbnailLoader.getInstance().load(
                holder.itemView.getContext(),
                holder.thumb,
                track.thumbnailUrl,
                R.drawable.ic_music);
        RowKeys.setRowSelected(holder.itemView, position == activePosition,
                holder.favoriteButton, holder.moreButton);
        holder.itemView.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION) return;
            listener.onTrackClick(adapterPosition, tracks.get(adapterPosition));
        });

        if (quick != null) quick.bind(track, holder.favoriteButton);
        holder.favoriteButton.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION || adapterPosition >= tracks.size()
                    || quick == null) return;
            // Solo el icono, en sitio: re-enlazar la fila hacía perder el foco (y Android lo mandaba
            // al menú: cambiaba a Canciones o la app se cerraba al mantener OK).
            quick.onClick(tracks.get(adapterPosition), holder.favoriteButton);
        });
        holder.moreButton.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION) return;
            if (moreClickListener != null) moreClickListener.onMoreClick(adapterPosition, tracks.get(adapterPosition));
        });
        // OK mantenido: el mismo menú que el botón de más opciones.
        holder.itemView.setOnLongClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION || moreClickListener == null) return false;
            moreClickListener.onMoreClick(adapterPosition, tracks.get(adapterPosition));
            return true;
        });
        RowKeys.bind(holder.itemView, holder.favoriteButton, holder.moreButton);
        TextScroll.bindRow(holder.itemView, holder.title, holder.subtitle);
    }

    @Override
    public int getItemCount() {
        return tracks.size() + (showMore ? 1 : 0);
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView index;
        final ImageView thumb;
        final TextView title;
        final TextView subtitle;
        final TextView duration;
        final android.widget.ImageButton favoriteButton;
        final android.widget.ImageButton moreButton;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            index = itemView.findViewById(R.id.row_index);
            thumb = itemView.findViewById(R.id.online_thumb);
            title = itemView.findViewById(R.id.online_title);
            subtitle = itemView.findViewById(R.id.online_subtitle);
            duration = itemView.findViewById(R.id.online_duration);
            favoriteButton = itemView.findViewById(R.id.online_favorite_button);
            moreButton = itemView.findViewById(R.id.online_more_button);
        }
    }
}
