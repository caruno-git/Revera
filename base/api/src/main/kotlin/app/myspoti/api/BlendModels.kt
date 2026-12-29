package app.myspoti.api

/** A Blend invitation just made: [link] is what to send, [id] what the link carries. */
data class BlendInvite(val id: String, val link: String)

data class BlendMember(val username: String, val name: String, val imageUrl: String?)

/** Where an invitation stands for the signed-in account. */
enum class BlendInvitationState {
    /** Made by this account, nobody has joined yet. */
    WAITING,
    /** Someone else's invitation, open to join. */
    JOINABLE,
    /** The Blend is full. */
    FULL,
    /** This account is in the Blend already ([BlendInvitation.playlist] opens it). */
    JOINED,
    /** The invitation or the Blend was deleted. */
    DELETED,
    UNKNOWN,
}

/** Who is in a Blend, as its page lists them, and the link that invites more people. */
data class BlendGroup(
    /** Spotify's heading for the list ("Other Blend members (2)"), translated. */
    val title: String?,
    /** Spotify's words for the invite button, translated. */
    val inviteLabel: String?,
    val link: String?,
    val members: List<BlendMember>,
)

/** The Blend's taste-match card: how close the members' tastes are, in Spotify's words and colours. */
data class BlendStory(
    val title: String,
    val subtitle: String?,
    /** The song that brings the members together, as Spotify says it. */
    val detail: String?,
    /** "#RRGGBB" colours, as Spotify gives them. */
    val background: String?,
    val titleColor: String?,
    val textColor: String?,
    val image: String?,
)

data class BlendInvitation(
    val state: BlendInvitationState,
    val title: String?,
    val subtitle: String?,
    /** Who made the invitation. */
    val inviter: BlendMember?,
    /** Who is in the Blend already. */
    val members: List<BlendMember>,
    /** The Blend playlist, once there is one. */
    val playlist: Uri?,
)
