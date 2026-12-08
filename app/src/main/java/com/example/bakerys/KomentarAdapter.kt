package com.example.bakerys

import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

data class CommentItem(
    val username: String,
    val text: String,
    val avatarColor: Int = Color.parseColor("#B8383B"),
    val avatarUrl: String? = null
)

class KomentarAdapter(
    private val commentList: MutableList<CommentItem>
) : RecyclerView.Adapter<KomentarAdapter.CommentViewHolder>() {

    inner class CommentViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvUser: TextView = itemView.findViewById(R.id.tvCommentUser)
        val tvText: TextView = itemView.findViewById(R.id.tvCommentText)
        val cvAvatar: MaterialCardView = itemView.findViewById(R.id.cvAvatar)
        val ivAvatar: ImageView? = itemView.findViewById(R.id.ivCommentAvatar)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CommentViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_komentar, parent, false)
        return CommentViewHolder(view)
    }

    override fun onBindViewHolder(holder: CommentViewHolder, position: Int) {
        val comment = commentList[position]
        holder.tvUser.text = comment.username
        holder.tvText.text = comment.text
        holder.cvAvatar.setCardBackgroundColor(comment.avatarColor)

        val avatarSource = comment.avatarUrl?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        val ivAvatar = holder.ivAvatar
        if (ivAvatar != null && avatarSource != null) {
            ivAvatar.visibility = View.VISIBLE
            ivAvatar.scaleType = ImageView.ScaleType.CENTER_CROP
            ivAvatar.imageTintList = null
            val localUri = try { Uri.parse(avatarSource) } catch (_: Exception) { null }
            ImageLoaderHelper.loadImage(
                imageView = ivAvatar,
                source = avatarSource,
                fallbackResId = R.drawable.bakery_mark,
                localUri = localUri
            )
        } else {
            ivAvatar?.visibility = View.GONE
            ivAvatar?.setImageDrawable(null)
        }
    }

    override fun getItemCount(): Int = commentList.size

    fun addComment(comment: CommentItem) {
        commentList.add(comment)
        notifyItemInserted(commentList.size - 1)
    }
}