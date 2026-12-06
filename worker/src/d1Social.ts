import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

interface AuthDeps { nowMs: number; nowSec?: () => number; fetcher?: typeof fetch; overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>; isStaff?: (uid: string, email?: string, emailVerified?: boolean) => Promise<boolean>; }
const FIELDS = ["displayName","age","dateOfBirth","gender","bio","cityLabel","country","coarseLatitude","coarseLongitude","geohash","geohash3","geohash4","interests","photoDataUrl","photoStoragePath","profilePhotos","photoStoragePaths","avatarSeed","discoverable","profileCompleted","suspended","hideOnlineStatus","photosVisibility","videosVisibility","infoVisibility","username","usernameChangeMonth","usernameChangesInMonth","pronouns","profileLink","pageInfo","category","isVerified","verifiedTier","isTestAccount","testCommunityId","pinnedPostIds"];
function reply(body: unknown, status=200) { return new Response(JSON.stringify(body), {status,headers:{"Content-Type":"application/json; charset=utf-8","Cache-Control":"no-store","X-Content-Type-Options":"nosniff"}}); }
async function auth(request: Request, env: Env, deps: AuthDeps): Promise<VerifiedFirebaseUser> {
 if (!env.FIREBASE_PROJECT_ID?.trim()) throw new HttpError(500,"SERVER_MISCONFIGURED","Firebase project is not configured.");
 return verifyFirebaseIdToken(extractBearerToken(request),{projectId:env.FIREBASE_PROJECT_ID,nowSec:deps.nowSec?.(),fetcher:deps.fetcher,overrideKeyByKid:deps.overrideKeyByKid});
}
export function profileVisibilityAllowed(level: unknown, follower: boolean, friend: boolean, match: boolean, isStaff = false): boolean {
 if (isStaff) return true;
 const v=typeof level==="string"?level.toUpperCase():"EVERYONE";
 if(v==="EVERYONE") return true;
 if(v==="FOLLOWERS_ONLY") return follower;
 if(v==="FRIENDS_ONLY") return follower || friend;
 if(v==="MATCHES_AND_FRIENDS") return follower || friend || match;
 return false;
}
export function serializeD1Profile(profile: Record<string,unknown>): string {
// D1 stores metadata only. Reject legacy inline image payloads rather than persisting
// base64 media in the relational database; callers must upload media to R2 first.

const containsInlineMedia = (value: unknown): boolean => {
 if (typeof value === "string") return /^data:[^,]*;base64,/i.test(value.trim());
 if (Array.isArray(value)) return value.some(item => containsInlineMedia(item));
 if (value && typeof value === "object") return Object.values(value as Record<string,unknown>).some(child => containsInlineMedia(child));
 return false;
};
if (containsInlineMedia(profile)) throw new HttpError(413,"INLINE_MEDIA_NOT_ALLOWED","Upload profile images to Cloudflare R2 before saving the profile.");
if (profile.photoDataUrl !== undefined && profile.photoDataUrl !== null && typeof profile.photoDataUrl !== "string") throw new HttpError(400,"INVALID_PROFILE_MEDIA","Profile photo reference must be a string.");
if (Array.isArray(profile.profilePhotos) && profile.profilePhotos.length > 12) throw new HttpError(400,"TOO_MANY_PROFILE_PHOTOS","A profile can contain at most 12 photo references.");
if (Array.isArray(profile.profilePhotos) && profile.profilePhotos.some(item => typeof item !== "string" || item.length > 2048)) throw new HttpError(400,"INVALID_PROFILE_MEDIA","Profile photo references must be strings no longer than 2048 characters.");
const serializedProfile = JSON.stringify(profile);
if (new TextEncoder().encode(serializedProfile).byteLength > 32768) throw new HttpError(413,"PROFILE_TOO_LARGE","Profile metadata exceeds the 32 KB limit.");
  return serializedProfile;
}

export async function handleD1ProfileRequest(request: Request, env: Env, deps: AuthDeps): Promise<Response> {
 if(!env.DB) throw new HttpError(503,"D1_NOT_CONFIGURED","D1 database binding DB is not available.");
 const user=await auth(request,env,deps), url=new URL(request.url), method=request.method.toUpperCase();
 if(method==="PUT" && url.pathname==="/v1/profile/me") {
  const body=await request.json().catch(()=>null) as Record<string,unknown>|null;
  if(!body||typeof body!=="object"||Array.isArray(body)) throw new HttpError(400,"INVALID_BODY","A profile object is required.");
  const incomingProfile:Record<string,unknown>={}; for(const key of FIELDS) if(body[key]!==undefined) incomingProfile[key]=body[key];
  const existingRow=await env.DB.prepare("SELECT payload FROM public_profiles WHERE uid=?").bind(user.uid).first<{payload:string}>();
  let existingProfile:Record<string,unknown>={};
  if(existingRow?.payload) { try { existingProfile=JSON.parse(existingRow.payload) as Record<string,unknown>; } catch { throw new HttpError(500,"PROFILE_DATA_INVALID","Stored profile data is invalid."); } }
  const profile:Record<string,unknown>={...existingProfile,...incomingProfile};
  // Verification, moderation, test-community assignment and username quota are
  // server-managed; never accept these flags from an ordinary profile save.
  for(const key of ["isVerified","verifiedTier","suspended","isTestAccount","testCommunityId","usernameChangeMonth","usernameChangesInMonth"]) {
   if(existingProfile[key] !== undefined) profile[key]=existingProfile[key]; else delete profile[key];
  }
  const now=new Date(deps.nowMs).toISOString();
  const previousUsername=typeof existingProfile.username==="string"?existingProfile.username.trim().toLowerCase():"";
  if(profile.username!==undefined && typeof profile.username!=="string") throw new HttpError(400,"INVALID_USERNAME","Username must be a string.");
  const username=typeof profile.username==="string"?profile.username.trim().toLowerCase():"";
  if(username!==previousUsername && username) {
   const month=now.slice(0,7), previousMonth=typeof existingProfile.usernameChangeMonth==="string"?existingProfile.usernameChangeMonth:"";
   const previousCount=Number(existingProfile.usernameChangesInMonth??0);
   const nextCount=previousMonth===month?previousCount+1:1;
   if(nextCount>3) throw new HttpError(429,"USERNAME_CHANGE_LIMIT","You can change your username up to three times per UTC month.");
   profile.usernameChangeMonth=month;
   profile.usernameChangesInMonth=nextCount;
  }
  if(username && !/^(?=.{3,30}$)[a-z0-9_](?:[a-z0-9_]|\.[a-z0-9_])*$/.test(username)) throw new HttpError(400,"INVALID_USERNAME","Username must be 3–30 characters using letters, numbers, dots or underscores.");
  const serializedProfile=serializeD1Profile(profile);
  const stmts=[
   env.DB.prepare("INSERT INTO users(uid,email,created_at,updated_at) VALUES(?,?,?,?) ON CONFLICT(uid) DO UPDATE SET email=COALESCE(excluded.email,users.email),updated_at=excluded.updated_at").bind(user.uid,user.email??null,now,now),
   env.DB.prepare("INSERT INTO public_profiles(uid,username,discoverable,suspended,photos_visibility,videos_visibility,info_visibility,geohash,geohash3,geohash4,test_community_id,payload,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(uid) DO UPDATE SET username=excluded.username,discoverable=excluded.discoverable,suspended=excluded.suspended,photos_visibility=excluded.photos_visibility,videos_visibility=excluded.videos_visibility,info_visibility=excluded.info_visibility,geohash=excluded.geohash,geohash3=excluded.geohash3,geohash4=excluded.geohash4,test_community_id=excluded.test_community_id,payload=excluded.payload,updated_at=excluded.updated_at").bind(user.uid,username||null,profile.discoverable===false?0:1,profile.suspended===true?1:0,profile.photosVisibility??"EVERYONE",profile.videosVisibility??"EVERYONE",profile.infoVisibility??"EVERYONE",profile.geohash??null,profile.geohash3??null,profile.geohash4??null,profile.testCommunityId??null,serializedProfile,now,now),
   env.DB.prepare("DELETE FROM usernames WHERE uid=?").bind(user.uid)
  ];
  if(username) stmts.push(env.DB.prepare("INSERT INTO usernames(username,uid,created_at) VALUES(?,?,?)").bind(username,user.uid,now));
  try { await env.DB.batch(stmts); } catch(e) { if(e instanceof Error && /unique|constraint/i.test(e.message)) throw new HttpError(409,"USERNAME_TAKEN","That username is already in use."); throw e; }
  return reply({ok:true,uid:user.uid,profile});
 }
 const prefix="/v1/profile/", target= url.pathname.startsWith(prefix)?decodeURIComponent(url.pathname.slice(prefix.length)):"";
 if(method!=="GET"||!target||target.includes("/")) throw new HttpError(404,"NOT_FOUND","Profile route not found.");
 if(target.length>128) throw new HttpError(400,"INVALID_UID","Invalid profile identifier.");
 const blocked=await env.DB.prepare("SELECT 1 FROM blocks WHERE (blocker_uid=? AND blocked_uid=?) OR (blocker_uid=? AND blocked_uid=?) LIMIT 1").bind(user.uid,target,target,user.uid).first();
 if(blocked) throw new HttpError(404,"NOT_FOUND","Profile not found.");
 const row=await env.DB.prepare("SELECT payload,discoverable,suspended,photos_visibility,videos_visibility,info_visibility FROM public_profiles WHERE uid=?").bind(target).first<Record<string,unknown>>();
 if(!row||row.suspended===1) throw new HttpError(404,"NOT_FOUND","Profile not found.");
 const staffRecord = deps.isStaff
  ? null
  : await env.DB.prepare("SELECT 1 AS staff FROM admins WHERE uid=? UNION ALL SELECT 1 AS staff FROM moderators WHERE uid=? LIMIT 1").bind(user.uid,user.uid).first();
 const isStaff = deps.isStaff ? await deps.isStaff(user.uid, user.email, user.emailVerified) : Boolean(staffRecord);
 const follower=await env.DB.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(user.uid,target).first();
 const friend=await env.DB.prepare("SELECT 1 FROM friendships WHERE (user_a=? AND user_b=?) OR (user_a=? AND user_b=?)").bind(user.uid,target,target,user.uid).first();
 const match=await env.DB.prepare("SELECT 1 FROM match_participants a JOIN match_participants b ON a.match_id=b.match_id JOIN matches m ON m.id=a.match_id WHERE a.user_uid=? AND b.user_uid=? AND m.conversation_type='MATCH' LIMIT 1").bind(user.uid,target).first();
 const owner=user.uid===target, isFollower=Boolean(follower)||owner, isFriend=Boolean(friend)||owner, isMatch=Boolean(match)||owner;
 const privateAccount = row.photos_visibility !== "EVERYONE" && row.videos_visibility !== "EVERYONE" && row.info_visibility !== "EVERYONE";
 if(!owner && !isStaff && privateAccount && !isFollower) throw new HttpError(404,"NOT_FOUND","Profile not found.");
 if(!owner && !isStaff && row.discoverable===0 && !isFollower) throw new HttpError(404,"NOT_FOUND","Profile not found.");
 let profile:Record<string,unknown>; try { profile=JSON.parse(String(row.payload??"{}")); } catch { throw new HttpError(500,"PROFILE_DATA_INVALID","Stored profile data is invalid."); }
 if(!owner) {
  if(!profileVisibilityAllowed(row.info_visibility,isFollower,isFriend,isMatch,isStaff)) for(const k of ["bio","age","dateOfBirth","gender","cityLabel","country","interests","pronouns","pageInfo","category"]) delete profile[k];
  if(!profileVisibilityAllowed(row.photos_visibility,isFollower,isFriend,isMatch,isStaff)) for(const k of ["photoDataUrl","photoStoragePath","profilePhotos","photoStoragePaths"]) delete profile[k];
  if(!profileVisibilityAllowed(row.videos_visibility,isFollower,isFriend,isMatch,isStaff)) profile.videos=[];
  for(const k of ["exactLatitude","exactLongitude","email","privateUser","password","authToken"]) delete profile[k];
 }
 return reply({ok:true,uid:target,profile,access:{isOwner:owner,isFollower,isFriend}});
}
